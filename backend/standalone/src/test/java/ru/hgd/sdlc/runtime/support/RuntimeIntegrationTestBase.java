package ru.hgd.sdlc.runtime.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

public abstract class RuntimeIntegrationTestBase {
    private static final Pattern ON_FAILURE_TRANSITION_PATTERN = Pattern.compile(
            "(?m)^\\s*on_failure:\\s*\\R\\s*transition:\\s*([^\\s#]+)\\s*$"
    );
    private static final Pattern START_NODE_PATTERN = Pattern.compile("(?m)^(\\s*start_node_id:\\s*[^\\n]+\\n)");
    private static final Pattern ON_FAILURE_BLOCK_PATTERN = Pattern.compile(
            "(?m)^([ \\t]*)on_failure:\\s*\\R\\1\\s+transition:\\s*[^\\n]*\\n?"
    );

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected SettingsService settingsService;

    @Autowired
    protected ScmProviderConfigService scmProviderConfigService;

    @Autowired
    protected ProjectRepository projectRepository;

    @Autowired
    protected WorkflowRepository flowVersionRepository;

    @Autowired
    protected ExecutionRunRepository runRepository;

    @Autowired
    protected ExecutionGateInstanceRepository gateInstanceRepository;

    @Autowired
    protected ExecutionAuditEventRepository auditEventRepository;

    @Autowired
    protected TeamRepository teamRepository;

    @Autowired
    protected UserRepository userRepository;

    @Autowired
    protected PasswordEncoder passwordEncoder;

    @Autowired
    protected ApplicationContext fixtureContext;

    @TempDir
    protected Path tempDir;

    /** Общий каталог класса тестов: переживает все тесты сьюта (инстансный
     *  @TempDir JUnit удаляет после каждого теста). */
    @TempDir
    protected static Path suiteTempDir;

    /** Bare-удалёнка — дорогой фикстурный объект (~10 git-подпроцессов);
     *  она не мутируется тестами (раны пушат в свои ветки), поэтому создаётся
     *  один раз на класс вместо каждого теста. */
    private static final Map<Class<?>, Path> REMOTE_REPO_PER_CLASS = new java.util.concurrent.ConcurrentHashMap<>();

    // Хэш одного и того же пароля годен повторно: BCrypt-хэш самодостаточен,
    // соли не обязаны быть уникальными в тестовых данных.
    private static final Map<String, String> PASSWORD_HASH_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    protected void resetRuntimeData() {
        if (fixtureContext.getEnvironment().matchesProfiles("test-v2")) {
            resetOwnedRuntimeData();
            return;
        }
        List<String> statements = List.of(
                "DELETE FROM benchmark_user_decisions",
                "DELETE FROM benchmark_recommendations",
                "DELETE FROM benchmark_comparison_snapshots",
                "DELETE FROM benchmark_evaluations",
                "DELETE FROM benchmark_process_metrics",
                "DELETE FROM benchmark_case_evidence",
                "DELETE FROM benchmark_run_cases",
                "UPDATE benchmark_runs SET judge_config_id=NULL",
                "DELETE FROM benchmark_judge_configs",
                "DELETE FROM benchmark_runs",
                "DELETE FROM benchmarks",
                "DELETE FROM benchmark_basket_cases",
                "DELETE FROM benchmark_baskets",
                "DELETE FROM run_purge_audit",
                "DELETE FROM gate_conversation_link",
                "DELETE FROM run_workspace_cleanup_log",
                "DELETE FROM server_metric_samples",
                "DELETE FROM assistant_chat_messages",
                "DELETE FROM assistant_proposals",
                "DELETE FROM assistant_conversations",
                "DELETE FROM publication_approvals",
                "DELETE FROM publication_jobs",
                "DELETE FROM publication_requests",
                "DELETE FROM outbound_hook_record",
                "DELETE FROM run_outbound_hook",
                "DELETE FROM audit_events",
                "DELETE FROM artifact_versions",
                "DELETE FROM gate_instances",
                "DELETE FROM external_gate_execution",
                "DELETE FROM run_external_gate_binding",
                "DELETE FROM node_executions",
                "DELETE FROM run_repositories",
                "DELETE FROM runs",
                "DELETE FROM run_schedules",
                "DELETE FROM outbound_hook",
                "DELETE FROM flows",
                "DELETE FROM external_adapter_config",
                "DELETE FROM external_gate_secrets",
                "DELETE FROM project_repositories",
                "DELETE FROM projects",
                "DELETE FROM scm_providers",
                "DELETE FROM idempotency_keys",
                "DELETE FROM system_settings WHERE setting_key NOT IN ('_internal.settings_revision', '_internal.execution_profiles')"
        );
        jdbcTemplate.batchUpdate(statements.toArray(new String[0]));
    }

    private void resetOwnedRuntimeData() {
        stopOwnedFixtureWork();
        clearOwnedRuntimeData();
    }

    protected void stopOwnedFixtureWork() {
        var session = fixtureContext.getBeanProvider(WorkerRegistrationSession.class).getIfAvailable();
        if (session != null) {
            var stops = fixtureContext.getBean(OwnedRunStopService.class);
            var active = jdbcTemplate.queryForList("SELECT id FROM runs WHERE worker_id=?", UUID.class,
                            session.identity().workerId()).stream()
                    .filter(id -> runRepository.findById(id).orElseThrow().getStatus().isActive()).toList();
            for (UUID runId : active) {
                stops.requestStop(runId, null, run -> {});
                wakeOwnedRun(runId);
                waitForRunStatus(runId, Duration.ofSeconds(15), RunStatus.CANCELLED, RunStatus.COMPLETED, RunStatus.FAILED);
            }
            var activities = fixtureContext.getBean(RunActivityRegistry.class);
            try {
                assertThat(activities.awaitWorkerLaunches(Duration.ofSeconds(10))).isTrue();
                assertThat(activities.awaitWorkerWriters(Duration.ofSeconds(10))).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while stopping fixture work", interrupted);
            }
        }
    }

    private void clearOwnedRuntimeData() {
        if (RuntimePersistenceDialect.from(jdbcTemplate) == RuntimePersistenceDialect.POSTGRESQL) {
            // Published flows and benchmark Runs are protected from deletion in the runtime.
            // The disposable fixture database can be truncated after its owned work has stopped.
            jdbcTemplate.execute("TRUNCATE runs, flows CASCADE");
        }
        jdbcTemplate.batchUpdate(
                "DELETE FROM scheduler_delivery_attempts",
                "DELETE FROM scheduler_job_executions",
                "DELETE FROM scheduled_tasks",
                "DELETE FROM notification_deliveries",
                "DELETE FROM workspace_cleanup_jobs",
                "DELETE FROM worker_metric_samples",
                "DELETE FROM run_read_revisions",
                "DELETE FROM benchmark_user_decisions",
                "DELETE FROM benchmark_recommendations",
                "DELETE FROM benchmark_comparison_snapshots",
                "DELETE FROM benchmark_evaluations",
                "DELETE FROM benchmark_process_metrics",
                "DELETE FROM benchmark_case_evidence",
                "DELETE FROM benchmark_run_cases",
                "UPDATE benchmark_runs SET judge_config_id=NULL",
                "DELETE FROM benchmark_judge_configs",
                "DELETE FROM benchmark_runs",
                "DELETE FROM benchmarks",
                "DELETE FROM benchmark_basket_cases",
                "DELETE FROM benchmark_baskets",
                "DELETE FROM run_purge_audit",
                "DELETE FROM gate_conversation_link",
                "DELETE FROM run_workspace_cleanup_log",
                "DELETE FROM assistant_chat_messages",
                "DELETE FROM assistant_proposals",
                "DELETE FROM assistant_conversations",
                "DELETE FROM publication_approvals",
                "DELETE FROM publication_jobs",
                "DELETE FROM publication_requests",
                "DELETE FROM outbound_hook_record",
                "DELETE FROM run_outbound_hook",
                "DELETE FROM audit_events",
                "DELETE FROM artifact_versions",
                "DELETE FROM debug_continuations",
                "DELETE FROM failure_snapshot_operations",
                "DELETE FROM run_input_files",
                "UPDATE runs SET pending_gate_id=NULL",
                "UPDATE external_gate_execution SET terminal_exchange_id=NULL",
                "DELETE FROM external_gate_callback",
                "DELETE FROM external_gate_exchange",
                "DELETE FROM external_gate_execution",
                "DELETE FROM run_external_gate_binding",
                "DELETE FROM gate_instances",
                "DELETE FROM node_executions",
                "DELETE FROM run_repositories",
                "UPDATE projects SET last_run_id=NULL",
                "UPDATE run_schedules SET last_run_id=NULL",
                "DELETE FROM runs",
                "DELETE FROM run_schedules",
                "DELETE FROM outbound_hook",
                "DELETE FROM flows",
                "DELETE FROM external_adapter_config",
                "DELETE FROM external_gate_secrets",
                "DELETE FROM project_repositories",
                "DELETE FROM projects",
                "DELETE FROM scm_providers",
                "DELETE FROM idempotency_keys",
                "DELETE FROM sessions",
                "DELETE FROM system_settings WHERE SUBSTRING(setting_key,1,10) <> '_internal.'"
                        + " AND setting_key <> 'runtime.worker.queue-poll-interval'");
    }

    protected void wakeOwnedRun(UUID runId) {
        fixtureContext.getBean(OwnedRunDispatcher.class).wake(runId);
    }

    private WorkerRegistryRepository.Identity readFixtureOwner;

    protected RunEntity persistOwnedRunFixture(RunEntity run) {
        var worker = fixtureContext.getBeanProvider(WorkerRegistrationSession.class).getIfAvailable();
        if (worker != null) {
            return persistOwnedRunFixture(run, worker.identity().workerId(), worker.workspaceRoot());
        }
        // Read-only API contexts have no local Worker session. Register the addressed fixture owner.
        if (readFixtureOwner == null) {
            readFixtureOwner = new WorkerRegistryRepository.Identity("read-fixture-" + UUID.randomUUID(), UUID.randomUUID());
            var registry = fixtureContext.getBean(WorkerRegistryRepository.class);
            assertThat(registry.insertStarting(new WorkerRegistryRepository.Registration(readFixtureOwner,
                    URI.create("http://localhost:8080/internal"), tempDir.toString(), "local", 1))).isTrue();
        }
        return persistOwnedRunFixture(run, readFixtureOwner.workerId(), tempDir.toString());
    }

    private RunEntity persistOwnedRunFixture(RunEntity run, String ownerId, String workspaceRoot) {
        run.setWorkspaceRoot(RunWorkspaceRoot.resolve(workspaceRoot, run.getId()).toString());
        var repository = fixtureContext.getBean(OwnedRunCreationRepository.class);
        new TransactionTemplate(fixtureContext.getBean(PlatformTransactionManager.class)).executeWithoutResult(
                transaction -> repository.insertRun(run, ownerId));
        return runRepository.findById(run.getId()).orElseThrow();
    }

    protected NodeExecutionEntity persistAttemptHistory(NodeExecutionEntity attempt) {
        var saved = fixtureContext.getBean(ExecutionNodeExecutionRepository.class).save(attempt);
        fixtureContext.getBean(AuditTxService.class).appendAudit(saved.getRunId(), saved.getId(), null,
                "node_execution_started", ActorType.SYSTEM, "runtime", Map.of());
        return saved;
    }

    protected void assertOwnerRunCleanupResult(UUID runId, Path workspacePath) throws IOException {
        var worker = fixtureContext.getBean(WorkerRegistrationSession.class);
        boolean secureOperations;
        try (var directory = Files.newDirectoryStream(Path.of(worker.workspaceRoot()))) {
            secureOperations = directory instanceof SecureDirectoryStream<?>;
        }
        var errors = jdbcTemplate.queryForList("""
                SELECT last_error FROM workspace_cleanup_jobs WHERE worker_id=? AND target_kind='RUN' AND target_key=?
                """, String.class, worker.identity().workerId(), runId.toString());
        if (secureOperations) {
            assertThat(workspacePath).doesNotExist();
            assertThat(errors).isEmpty();
        } else {
            assertThat(workspacePath).exists();
            assertThat(errors).containsExactly("Cleanup could not verify or remove the target (IOException)");
        }
    }

    protected void configureRuntime(Path workspaceRoot, String catalogRepoUrl) {
        var session = fixtureContext.getBeanProvider(WorkerRegistrationSession.class).getIfAvailable();
        if (session != null && fixtureContext.getEnvironment().matchesProfiles("test-v2")) {
            workspaceRoot = Path.of(session.workspaceRoot());
        }
        UUID catalogProviderId = scmProviderConfigService.create(
                "Runtime Provider " + UUID.randomUUID(),
                "github",
                "https://api.github.com",
                "Runtime Test",
                "test-token"
        ).id();
        settingsService.updateWorkspaceRoot(workspaceRoot.toAbsolutePath().toString(), "test");
        settingsService.updateRuntimeCodingAgent("codex", "test");
        settingsService.updateAiTimeoutSeconds(60, "test");
        settingsService.updateCatalogSettings(
                catalogRepoUrl == null ? "" : catalogRepoUrl,
                "main",
                true,
                "pr",
                "",
                "",
                "",
                "",
                "",
                catalogProviderId,
                "Runtime Test",
                "runtime-test@example.com",
                "test"
        );
        if (session != null && fixtureContext.getEnvironment().matchesProfiles("test-v2")) {
            awaitWorkerSettingsApplied(session.identity().workerId());
        }
    }

    protected void awaitWorkerSettingsApplied(String workerId) {
        Long revision = jdbcTemplate.queryForObject("""
                SELECT CAST(setting_value AS BIGINT) FROM system_settings
                WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForList("""
                        SELECT settings_applied_revision FROM run_workers
                        WHERE worker_id = ? AND state = 'READY'
                        """, Long.class, workerId)).containsExactly(revision));
    }

    protected String loginAsTestUser() throws Exception {
        return login("test", "test");
    }

    protected String loginAsAdmin() throws Exception {
        return login("admin", "admin");
    }

    protected String login(String username, String password) throws Exception {
        return loginFresh(username, password);
    }

    protected String loginFresh(String username, String password) throws Exception {
        String loginPayload = objectMapper.writeValueAsString(Map.of(
                "username", username,
                "password", password
        ));
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginPayload))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readTree(response).path("data").path("token").asText();
    }

    protected Project createProject(String repoUrl) {
        return createProject(repoUrl, Project.DEFAULT_TEAM_ID);
    }

    protected Project createProject(String repoUrl, UUID teamId) {
        Instant now = Instant.now();
        UUID scmProviderId = createRuntimeScmProvider();
        Project project = Project.builder()
                .id(UUID.randomUUID())
                .name("Runtime Test Project")
                .teamId(teamId)
                .scmProviderId(scmProviderId)
                .status(ProjectStatus.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build();
        Project saved = projectRepository.save(project);
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'main', ?, ?, ?, ?, 0)
                """,
                UUID.randomUUID(),
                saved.getId(),
                repoUrl,
                "main",
                java.sql.Timestamp.from(saved.getCreatedAt()),
                java.sql.Timestamp.from(saved.getUpdatedAt())
        );
        return saved;
    }

    protected UUID createRuntimeScmProvider() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbcTemplate.update(
                """
                INSERT INTO scm_providers (
                    id, name, scm_provider, api_base_url, username, api_token, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'github', 'https://api.github.com', 'git-bot', 'test-token', ?, ?, 0)
                """,
                id,
                "Runtime Provider " + id,
                java.sql.Timestamp.from(now),
                java.sql.Timestamp.from(now)
        );
        return id;
    }

    protected String projectRepoUrl(Project project) {
        return jdbcTemplate.queryForObject(
                "SELECT repo_url FROM project_repositories WHERE project_id = ? ORDER BY alias LIMIT 1",
                String.class,
                project.getId()
        );
    }

    protected Team createTeam(String name) {
        Instant now = Instant.now();
        Team team = Team.builder()
                .id(UUID.randomUUID())
                .name("Team " + name)
                .defaultTeam(false)
                .status(TeamStatus.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return teamRepository.save(team);
    }

    protected User createTeamUser(String username, String password, TeamRole teamRole, UUID teamId) {
        Instant now = Instant.now();
        Role legacyRole = Role.valueOf(teamRole.name());
        User user = User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .globalRole((GlobalRole) null)
                .teamRole(teamRole)
                .teamId(teamId)
                .role(legacyRole)
                .roles(java.util.Set.of(legacyRole))
                .passwordHash(PASSWORD_HASH_CACHE.computeIfAbsent(password, passwordEncoder::encode))
                .enabled(true)
                .createdAt(now)
                .build();
        return userRepository.save(user);
    }

    protected FlowVersion createPublishedFlow(String flowId, String flowYaml, String startNodeId) {
        return createPublishedFlow(flowId, flowYaml, startNodeId, "codex");
    }

    protected FlowVersion createPublishedFlow(String flowId, String flowYaml, String startNodeId, String codingAgent) {
        return createFlowVersion(flowId, flowYaml, startNodeId, FlowStatus.PUBLISHED, codingAgent);
    }

    protected FlowVersion createDraftFlow(String flowId, String flowYaml, String startNodeId) {
        return createFlowVersion(flowId, flowYaml, startNodeId, FlowStatus.DRAFT, "codex");
    }

    protected FlowVersion createDraftFlow(String flowId, String flowYaml, String startNodeId,
            PublicationStatus publicationStatus) {
        return createFlowVersion(flowId, flowYaml, startNodeId, FlowStatus.DRAFT, "codex", publicationStatus);
    }

    private FlowVersion createFlowVersion(String flowId, String flowYaml, String startNodeId, FlowStatus status,
            String codingAgent) {
        return createFlowVersion(flowId, flowYaml, startNodeId, status, codingAgent, PublicationStatus.PUBLISHED);
    }

    private FlowVersion createFlowVersion(String flowId, String flowYaml, String startNodeId, FlowStatus status,
            String codingAgent, PublicationStatus publicationStatus) {
        String normalizedFlowYaml = normalizeLegacyFlowYaml(flowYaml, startNodeId);
        String version = "1.0";
        Instant now = Instant.now();
        String sourcePath = "flows/" + flowId + "/" + version;
        materializeFlowToMirror(sourcePath, normalizedFlowYaml);
        FlowVersion flow = FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(flowId)
                .version(version)
                .canonicalName(flowId + "@" + version)
                .status(status)
                .title(flowId)
                .description("runtime test flow")
                .startNodeId(startNodeId)
                .codingAgent(codingAgent)
                .flowYaml(normalizedFlowYaml)
                .checksum(status == FlowStatus.PUBLISHED
                        ? ru.hgd.sdlc.domain.shared.util.ChecksumUtil.sha256(normalizedFlowYaml) : null)
                .teamCode("qa")
                .platformCode("BACK")
                .tags(List.of("runtime", "test"))
                .flowKind("analysis")
                .riskLevel("low")
                .approvalStatus(publicationStatus == PublicationStatus.DRAFT ? FlowApprovalStatus.DRAFT : FlowApprovalStatus.PUBLISHED)
                .approvedBy(publicationStatus == PublicationStatus.DRAFT ? null : "test")
                .approvedAt(publicationStatus == PublicationStatus.DRAFT ? null : now)
                .publishedAt(publicationStatus == PublicationStatus.DRAFT ? null : now)
                .sourceRef("local")
                .sourcePath(sourcePath)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .publicationStatus(publicationStatus)
                .scope("organization")
                .publishedCommitSha(null)
                .publishedPrUrl(null)
                .lastPublishError(null)
                .savedBy("test")
                .savedAt(now)
                .build();
        return flowVersionRepository.save(flow);
    }

    private String normalizeLegacyFlowYaml(String flowYaml, String startNodeId) {
        if (flowYaml == null || flowYaml.isBlank()) {
            return flowYaml;
        }
        String normalized = flowYaml;
        if (!normalized.contains("\nfailure_node_id:")) {
            String failureNodeId = detectFailureNodeId(normalized, startNodeId);
            Matcher startNodeMatcher = START_NODE_PATTERN.matcher(normalized);
            if (startNodeMatcher.find()) {
                normalized = startNodeMatcher.replaceFirst(startNodeMatcher.group(1) + "failure_node_id: " + failureNodeId + "\n");
            }
        }
        normalized = ON_FAILURE_BLOCK_PATTERN.matcher(normalized).replaceAll("");
        normalized = ensureAiRoutingType(normalized);
        return normalized;
    }

    private String detectFailureNodeId(String flowYaml, String fallback) {
        Matcher onFailureMatcher = ON_FAILURE_TRANSITION_PATTERN.matcher(flowYaml);
        if (onFailureMatcher.find()) {
            return onFailureMatcher.group(1);
        }

        String[] lines = flowYaml.split("\\R");
        String currentNodeId = null;
        String firstTerminalNodeId = null;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- id:")) {
                currentNodeId = trimmed.substring("- id:".length()).trim();
                continue;
            }
            if ("type: terminal".equals(trimmed) && currentNodeId != null && !currentNodeId.isBlank()) {
                firstTerminalNodeId = currentNodeId;
                break;
            }
        }
        if (firstTerminalNodeId != null && !firstTerminalNodeId.isBlank()) {
            return firstTerminalNodeId;
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback;
        }
        return "complete";
    }

    private String ensureAiRoutingType(String flowYaml) {
        String[] lines = flowYaml.split("\\R", -1);
        StringBuilder out = new StringBuilder(flowYaml.length() + 128);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            out.append(line);
            if (i < lines.length - 1) {
                out.append('\n');
            }

            String trimmed = line.trim();
            if (!"type: ai".equals(trimmed)) {
                continue;
            }
            String indent = line.substring(0, line.indexOf("type: ai"));
            String next = i + 1 < lines.length ? lines[i + 1].trim() : "";
            if (next.startsWith("routing_type:")) {
                continue;
            }
            out.append(indent).append("routing_type: static");
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }
        return out.toString();
    }

    private void materializeFlowToMirror(String sourcePath, String flowYaml) {
        try {
            Path mirrorRoot = resolveCatalogMirrorRoot();
            Path flowFile = mirrorRoot.resolve(sourcePath).resolve("FLOW.yaml").normalize();
            Files.createDirectories(flowFile.getParent());
            Files.writeString(flowFile, flowYaml, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to materialize flow yaml in catalog mirror", ex);
        }
    }

    private Path resolveCatalogMirrorRoot() {
        String repoUrl = settingsService.getCatalogRepoUrl();
        String suffix = Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
        return Path.of(settingsService.getWorkspaceRoot()).toAbsolutePath().normalize()
                .resolve(".catalog-repo")
                .resolve(suffix);
    }

    protected Path initGitRemoteRepo() {
        return initGitRemoteRepo(tempDir);
    }

    /** Один bare-репозиторий на класс: в @BeforeEach-фикстурах экономит
     *  ~десяток git-подпроцессов на каждый тест. */
    protected Path initGitRemoteRepoOnce() {
        java.nio.file.Path classRoot = suiteTempDir.resolve(getClass().getSimpleName());
        return REMOTE_REPO_PER_CLASS.computeIfAbsent(getClass(), cls -> initGitRemoteRepo(classRoot));
    }

    protected Path initGitRemoteRepo(Path root) {
        try {
            Path seedRepo = root.resolve("seed-repo-" + UUID.randomUUID());
            // имя файла стабильно: baseline-снапшоты пинят remote-repo.git;
            // уникальность обеспечивает каталог класса в once-варианте
            Path remoteRepo = root.resolve("remote-repo.git");
            Files.createDirectories(seedRepo);
            runFixtureCommand(root, "git", "init", seedRepo.toAbsolutePath().toString());
            runFixtureCommand(seedRepo, "git", "config", "user.email", "runtime-test@example.com");
            runFixtureCommand(seedRepo, "git", "config", "user.name", "Runtime Test");
            Files.writeString(
                    seedRepo.resolve("README.md"),
                    "# Runtime integration test\n",
                    StandardCharsets.UTF_8
            );
            runFixtureCommand(seedRepo, "git", "add", ".");
            runFixtureCommand(seedRepo, "git", "commit", "-m", "Initial commit");
            runFixtureCommand(seedRepo, "git", "branch", "-M", "main");
            runFixtureCommand(root, "git", "init", "--bare", remoteRepo.toAbsolutePath().toString());
            runFixtureCommand(seedRepo, "git", "remote", "add", "origin", remoteRepo.toAbsolutePath().toString());
            runFixtureCommand(seedRepo, "git", "push", "-u", "origin", "main");
            // Bare-репозиторий создаётся с HEAD → init.defaultBranch (на CI это часто
            // master). Без явного указания клон (например в commitFileToRemote) чекаутил
            // бы master и пушил фикстуры в неверную ветку, а run работает с main. Жёстко
            // выставляем HEAD удалёнки на main, чтобы клоны были детерминированы на любой ОС.
            runFixtureCommand(remoteRepo, "git", "symbolic-ref", "HEAD", "refs/heads/main");
            return remoteRepo;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to initialize git fixture repository", ex);
        }
    }

    protected UUID createRunViaApi(String token, UUID projectId, String flowCanonicalName, String featureRequest) throws Exception {
        return createRunViaApi(token, projectId, flowCanonicalName, featureRequest, "isolated_attempt_sessions");
    }

    protected UUID createRunViaApi(
            String token,
            UUID projectId,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode
    ) throws Exception {
        return createRunViaApi(token, projectId, flowCanonicalName, featureRequest, aiSessionMode, null);
    }

    protected UUID createRunViaApi(
            String token,
            UUID projectId,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode,
            String gateMode
    ) throws Exception {
        return createRunViaApi(token, projectId, flowCanonicalName, featureRequest, aiSessionMode, gateMode, null);
    }

    protected UUID createRunViaApi(
            String token,
            UUID projectId,
            String flowCanonicalName,
            String featureRequest,
            String aiSessionMode,
            String gateMode,
            Map<String, Object> env
    ) throws Exception {
        String idempotencyKey = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("project_id", projectId);
        payload.put("flow_canonical_name", flowCanonicalName);
        payload.put("feature_request", featureRequest);
        payload.put("ai_session_mode", aiSessionMode);
        payload.put("publish_mode", "local");
        if (gateMode != null && !gateMode.isBlank()) {
            payload.put("gate_mode", gateMode);
        }
        if (env != null) {
            payload.put("env", env);
        }
        String body = objectMapper.writeValueAsString(payload);
        MvcResult result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("run_id").asText());
    }

    protected RunEntity waitForRunStatus(UUID runId, Duration timeout, RunStatus... statuses) {
        List<RunStatus> expected = List.of(statuses);
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            RunEntity run = runRepository.findById(runId)
                    .orElseThrow(() -> new IllegalStateException("Run not found: " + runId));
            if (expected.contains(run.getStatus())) {
                return run;
            }
            sleep(50);
        }
        RunEntity current = runRepository.findById(runId).orElse(null);
        Assertions.fail("Run did not reach expected status " + expected + ", current="
                + (current == null ? "null" : current.getStatus()));
        return null;
    }

    protected String terminalFlowFixtureYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Schedule runtime flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    protected String publicationGateFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Publication gate
                status: published
                start_node_id: review
                failure_node_id: complete
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: Review changes.
                    produced_artifacts: []
                    expected_mutations: []
                    assignee: TEAM_MEMBER
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: review
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    protected void approvePublicationGate(UUID runId, String token) throws Exception {
        var gate = waitForGateStatus(runId, Duration.ofSeconds(30), GateStatus.AWAITING_ASSIGNEE_DECISION);
        mockMvc.perform(post("/api/gates/{gateId}/approve", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(),
                                "comment", "Approved", "reviewed_artifact_version_ids", List.of()))))
                .andExpect(status().isAccepted());
        wakeOwnedRun(runId);
    }

    protected GateInstanceEntity waitForGateStatus(UUID runId, Duration timeout, GateStatus... statuses) {
        List<GateStatus> expected = List.of(statuses);
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            GateInstanceEntity gate = gateInstanceRepository.findByRunIdOrderByOpenedAtDesc(runId)
                    .stream()
                    .findFirst()
                    .orElse(null);
            if (gate != null && expected.contains(gate.getStatus())) {
                return gate;
            }
            sleep(50);
        }
        Assertions.fail("Gate did not reach expected status " + expected);
        return null;
    }

    protected JsonNode parseJson(String body) throws Exception {
        return objectMapper.readTree(body);
    }

    protected String encodeBase64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    protected String readBody(MvcResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to read response body", ex);
        }
    }

    protected String runFixtureCommand(Path workDir, String... command) throws IOException {
        Process process = new ProcessBuilder(command)
                .directory(workDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        try {
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IllegalStateException("Command failed (" + String.join(" ", command) + "):\n" + output);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Command interrupted: " + String.join(" ", command), ex);
        }
        return output.trim();
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting", ex);
        }
    }
}
