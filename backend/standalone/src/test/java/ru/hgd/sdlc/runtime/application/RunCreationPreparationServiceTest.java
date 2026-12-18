package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowVersionQueries;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.RunModelReplacementEntry;
import ru.hgd.sdlc.application.execution.command.UserFilePayload;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.mcp.McpSettingsResolver;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.RunCreationGuard;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizer;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectRepositoryQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RunCreationPreparationServiceTest {
    private static final Instant NOW = Instant.parse("2026-07-11T00:00:00Z");
    private static final Duration HEARTBEAT_TIMEOUT = Duration.ofMinutes(2);
    private static final String FLOW = "my-flow@1.0";
    private static final String HEADER = """
            id: my-flow
            version: "1.0"
            canonical_name: my-flow@1.0
            title: My flow
            start_node_id: draft
            failure_node_id: done
            """;
    private static final String TERMINAL = """
              - id: done
                type: terminal
                title: Done
                execution_context: []
            """;
    private static final String AI_NODE = """
              - id: draft
                type: ai
                title: Draft
                routing_type: static
                instruction: Implement
                on_success: {transition: done}
            """;

    @TempDir Path volume;
    private final UUID projectId = UUID.randomUUID();
    private final Project project = Project.builder().id(projectId).name("Project").status(ProjectStatus.ACTIVE).build();
    private final User actor = User.builder().id(UUID.randomUUID()).username("dev").build();
    private final WorkerRegistryRepository.Identity owner = new WorkerRegistryRepository.Identity("worker-1", UUID.randomUUID());
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final JsonPayloads json = new JsonPayloads(objectMapper);
    private final FlowYamlParser parser = new FlowYamlParser(new JsonSchemaValidator(objectMapper));
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ProjectQueries projects = mock(ProjectQueries.class);
    private final ProjectTransactionQueries projectLocks = mock(ProjectTransactionQueries.class);
    private final ProjectRepositoryQueries projectRepositories = mock(ProjectRepositoryQueries.class);
    private final FlowVersionQueries flows = mock(FlowVersionQueries.class);
    private final WorkerSettingQueries settings = mock(WorkerSettingQueries.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final OwnedRunCreationRepository created = mock(OwnedRunCreationRepository.class);
    private final RunRepositoryRepository repositories = mock(RunRepositoryRepository.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final CodingAgentModelCatalogPort modelCatalog = mock(CodingAgentModelCatalogPort.class);
    private final ExternalGateBindingService externalGates = mock(ExternalGateBindingService.class);
    private final AuditTxService audit = mock(AuditTxService.class);
    private RunCreationPreparationService preparation;
    private FlowVersion flow;

    @BeforeEach
    void setUp() {
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(projectLocks.lockById(projectId)).thenReturn(Optional.of(project));
        when(authorization.requireLaunchFromRunConsole(projectId, actor)).thenReturn(project);
        when(authorization.requireLaunchFromProductUi(projectId, actor)).thenReturn(project);
        selectRepositories(repository("main", "main"));
        publishedFlow("", AI_NODE + "    model: model-a\n    execution_context: []\n");
        when(modelCatalog.loadSharedSnapshot("codex")).thenReturn(Optional.of(new CatalogModels(
                List.of(new AcpModelInfo("model-a", "Model A", null)), "agent:codex", "compatible", "1", 1, 17)));

        var requirements = new OwnedRunAdmission.Requirements("compatible", 17, HEARTBEAT_TIMEOUT);
        var registration = new WorkerRegistryRepository.Registration(owner, URI.create("http://worker-1:8080"),
                volume.toString(), "compatible", 2);
        when(registry.findAssignableWorkers("compatible", 17, HEARTBEAT_TIMEOUT)).thenReturn(List.of(owner));
        when(queue.countReadyByWorker(List.of(owner.workerId()))).thenReturn(Map.of());
        when(registry.lockAssignableWorker(owner, "compatible", 17, HEARTBEAT_TIMEOUT)).thenReturn(true);
        when(registry.lockReadyIncarnations(Set.of(owner))).thenReturn(true);
        when(registry.findByWorkerId(owner.workerId())).thenReturn(Optional.of(new WorkerRegistryRepository.Entry(
                registration, WorkerRegistryRepository.State.READY, NOW, 17, false, null)));
        var admission = new OwnedRunAdmission(new WorkerPlacementService(registry, queue), registry, created,
                () -> requirements);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("admission", admission);

        ClockPort clock = () -> NOW;
        IdentityPort identities = mock(IdentityPort.class);
        when(identities.resolveActorId(actor)).thenReturn(actor.getId().toString());
        when(identities.resolveActorId(null)).thenReturn("system");
        var modelResolution = new RunModelResolutionService(modelCatalog, objectMapper, settings);
        var snapshots = new CatalogExecutionSnapshots(mock(SkillVersionQueries.class),
                mock(SubagentVersionQueries.class), flows, new SkillPackageService(CatalogTextLength.CODE_POINTS),
                parser, json, mock(JdbcTemplate.class), mock(CatalogOperationLeaseStore.class));
        var creationTx = new RunCreationTxService(new RunCreationGuard(projectLocks, runs, settings), runs,
                repositories, externalGates, audit, json, clock, snapshots);
        var startup = new RuntimeStartupAdmission();
        startup.applicationReady();
        preparation = new RunCreationPreparationService(runs, flows, creationTx, audit, parser, clock, identities,
                json, new FlowSnapshotPathNormalizer(), new CreateRunValidator(), projects,
                new AiInstructionEnvVarScanner(), authorization, externalGates,
                new RunRepositorySelectionService(projectRepositories), new MultirepoFlowPathService(),
                mock(ScmProviderUsageService.class), new McpRunSnapshotService(
                        new McpSettingsResolver(mock(McpServerSettingsRepository.class), objectMapper), objectMapper),
                modelResolution, new RunUserFilePreparation(), beans.getBeanProvider(LegacyRunPreparation.class),
                startup, beans.getBeanProvider(OwnedRunAdmission.class));
    }

    @Test
    void createRunRejectsStaleInteractiveModelConfirmationBeforePersistence() {
        modelRequiringReplacement();
        var error = assertThrows(RunModelException.class, () -> create(modelCommand("run_console", false,
                List.of(new RunModelReplacementEntry("draft", "legacy", "other-model"))), actor));
        assertEquals("RUN_MODEL_CONFIRMATION_STALE", error.getErrorCode());
        verifyNoInteractions(created, repositories, audit);
    }

    @Test
    void createRunUsesImplicitModelConfirmationForNonInteractiveRunConsoleLaunch() {
        modelRequiringReplacement();
        RunEntity run = create(modelCommand("run_console", false, List.of()), null);
        assertModelResolution(run, "implicit");
    }

    @Test
    void createProductUiRunIgnoresExplicitConfirmationFlag() {
        modelRequiringReplacement();
        RunEntity run = create(modelCommand("product_ui", true, List.of()), actor);
        assertModelResolution(run, "implicit");
        verify(authorization).requireLaunchFromProductUi(projectId, actor);
    }

    @Test
    void createRunPersistsConfirmedModelResolutionAndResolvedFlowSnapshot() {
        modelRequiringReplacement();
        RunEntity run = create(modelCommand("run_console", false,
                List.of(new RunModelReplacementEntry("draft", "legacy", "model-a"))), actor);
        assertModelResolution(run, "explicit");
        assertThat(json.parseMap(run.getLaunchParamsJson())).containsEntry("runModel", "model-a");
        verify(created).insertRun(run, owner.workerId());
    }

    @Test
    void createRunConfirmsAllPendingReplacementsWhenBooleanFlagSet() {
        modelRequiringReplacement();
        RunEntity run = create(modelCommand("run_console", true, List.of()), actor);
        assertModelResolution(run, "explicit");
    }

    @Test
    void createRunSkipsModelResolutionWhenFlowHasNoAiNodes() {
        publishedFlow("", """
                  - id: draft
                    type: command
                    title: Check
                    execution_context: []
                    instruction: make check
                    on_success: {transition: done}
                """);
        RunEntity run = create(modelCommand("run_console", false, List.of()), null);
        verifyNoInteractions(modelCatalog);
        assertThat(run.getModelResolutionJson()).isNull();
    }

    @Test
    void createRunStoresNormalizedSingleRepositoryFlowSnapshot() {
        publishedFlow("""
                groups:
                  - {id: specification, title: Specification}
                env_fields:
                  - {key: check_name, title: Check, hint: Jenkins}
                """, AI_NODE + """
                    group_id: specification
                    execution_context:
                      - {type: file, scope: project, path: docs/input.md, required: true}
                      - {type: file, scope: run, path: notes/input.md, required: true}
                    produced_artifacts:
                      - {scope: project, path: openspec/changes/*/proposal.md, required: true}
                    expected_mutations:
                      - {scope: project, path: './src\\main\\java\\App.java', required: true}
                """);
        RunEntity run = create(repositoriesCommand(null, List.of("main"), Map.of(), null, Map.of()), null);
        var saved = json.parse(run.getFlowSnapshotJson(), FlowModel.class);
        var node = saved.getNodes().getFirst();
        assertEquals("specification", saved.getGroups().getFirst().id());
        assertEquals("Specification", saved.getGroups().getFirst().title());
        assertEquals("specification", node.getGroupId());
        assertEquals(parser.parse(flow.getFlowYaml()).getEnvFields(), saved.getEnvFields());
        assertEquals("main/docs/input.md", node.getExecutionContext().getFirst().getPath());
        assertEquals("notes/input.md", node.getExecutionContext().get(1).getPath());
        assertEquals("main/openspec/changes/*/proposal.md", node.getProducedArtifacts().getFirst().getPath());
        assertEquals("main/src/main/java/App.java", node.getExpectedMutations().getFirst().getPath());
    }

    @Test
    void createRunUsesProjectRepositoryDefaultBranchesWhenTargetBranchMissing() {
        selectRepositories(repository("main", "trunk"), repository("frontend", "develop"));
        publishedFlow("multirepository: true\n", AI_NODE + "    execution_context: []\n");
        var run = create(repositoriesCommand(null, List.of("main", "frontend"), Map.of(), null, Map.of()), null);
        assertEquals("trunk", run.getTargetBranch());
        assertBranches(Map.of("main", "trunk", "frontend", "develop"));
    }

    @Test
    void singleRepositoryFlowUsesFlowRepositoryAliasWhenMultipleRepositoriesAreSelected() {
        selectRepositories(repository("api", "main"), repository("web", "develop"));
        publishedFlow("", AI_NODE + """
                    execution_context: []
                    expected_mutations:
                      - {scope: project, path: src/App.java, required: true}
                """);
        var run = create(repositoriesCommand(null, List.of("api", "web"), Map.of(), "web", Map.of()), null);
        var saved = json.parse(run.getFlowSnapshotJson(), FlowModel.class);
        assertEquals("web/src/App.java", saved.getNodes().getFirst().getExpectedMutations().getFirst().getPath());
        assertEquals("develop", run.getTargetBranch());
        assertBranches(Map.of("api", "main", "web", "develop"));
    }

    @Test
    void singleRepositoryFlowStoresSelectedRepositoryAliasSnapshot() {
        selectRepositories(repository("api", "develop"));
        var run = create(repositoriesCommand(null, List.of("api"), Map.of(), null, Map.of()), null);
        assertThat(json.parseMap(run.getLaunchParamsJson())).containsEntry("flowRepositoryAlias", "api");
        assertBranches(Map.of("api", "develop"));
    }

    @Test
    void createRunStoresRepositoryBranchOverridesAsEffectiveBranches() {
        selectRepositories(repository("main", "trunk"), repository("frontend", "develop"));
        publishedFlow("multirepository: true\n", AI_NODE + "    execution_context: []\n");
        create(repositoriesCommand(null, List.of("main", "frontend"), Map.of(), null,
                Map.of("frontend", "release/ui")), null);
        assertBranches(Map.of("main", "trunk", "frontend", "release/ui"));
    }

    @Test
    void createRunAllowsExtraSelectedRepositoriesAsContextOnly() {
        selectRepositories(repository("api", "main"), repository("docs", "develop"));
        publishedFlow("multirepository: true\n", AI_NODE + """
                    execution_context:
                      - {type: file, scope: project, path: 'backend:src/input.md', required: true}
                """);
        var run = create(repositoriesCommand(null, List.of("api", "docs"), Map.of("backend", "api"), null,
                Map.of()), null);
        var saved = json.parse(run.getFlowSnapshotJson(), FlowModel.class);
        assertEquals("api/src/input.md", saved.getNodes().getFirst().getExecutionContext().getFirst().getPath());
        assertBranches(Map.of("api", "main", "docs", "develop"));
    }

    @Test
    void createRunPrefersRepositoryOverrideOverLegacyTargetBranchForPrimary() {
        selectRepositories(repository("main", "trunk"), repository("frontend", "develop"));
        publishedFlow("multirepository: true\n", AI_NODE + "    execution_context: []\n");
        var run = create(repositoriesCommand("old-branch", List.of("main", "frontend"), Map.of(), null,
                Map.of("main", "release/main")), null);
        assertEquals("release/main", run.getTargetBranch());
        assertBranches(Map.of("main", "release/main", "frontend", "develop"));
    }

    @Test
    void createRunRejectsRepositoryBranchOverrideForUnselectedAlias() {
        var exception = assertThrows(ValidationException.class, () -> create(repositoriesCommand(null,
                List.of("main"), Map.of(), null, Map.of("frontend", "release/ui")), null));
        assertEquals("repository_branch_overrides contains unselected alias: frontend", exception.getMessage());
        verifyNoInteractions(created, repositories, audit);
    }

    @Test
    void tooManyLaunchFilesAreRejectedBeforeAdmission() {
        var files = IntStream.range(0, 11).mapToObj(index -> new UserFilePayload("file-" + index + ".md", "c3BlYw==")).toList();
        var exception = assertThrows(ValidationException.class, () -> create(attachmentsCommand(files), actor));
        assertEquals("too many user files (max 10)", exception.getMessage());
        verifyNoInteractions(created, repositories, audit);
        assertThat(volume.resolve("runs")).doesNotExist();
    }

    @Test
    void launchPersistsOwnedUserFilesAndCreationAuditWithoutWorkspace() {
        byte[] content = "Спецификация\r\n".getBytes(StandardCharsets.UTF_8);
        var run = create(attachmentsCommand(List.of(new UserFilePayload("spec.md", Base64.getEncoder().encodeToString(content)))), actor);
        var order = inOrder(created, audit);
        order.verify(created).insertRun(run, owner.workerId());
        order.verify(created).insertLaunchFile(eq(run.getId()), eq(0), eq("spec.md"), aryEq(content));
        order.verify(audit).appendAuditInCurrentTransaction(eq(run.getId()), isNull(), isNull(), eq("run_created"),
                eq(ActorType.HUMAN), eq(actor.getId().toString()), any(), eq(NOW));
        assertEquals("[]", run.getContextFileManifestJson());
        assertEquals(RunStatus.CREATED, run.getStatus());
        assertThat(Path.of(run.getWorkspaceRoot())).doesNotExist();
        assertEquals(actor.getId().toString(), run.getCreatedBy());
    }

    @Test
    void createRunAllowsSharedRunSessionForCodexWithoutPreGeneratedSessionId() {
        var command = new CreateRunCommand(projectId, null, FLOW, "Implement", "run_console", "shared_run_session",
                "local", null, "work", false);
        var run = create(command, null);
        assertEquals(AiSessionMode.SHARED_RUN_SESSION, run.getAiSessionMode());
        assertThat(run.getRunSessionId()).isNull();
        assertEquals(RunPublishMode.LOCAL, run.getPublishMode());
        assertEquals(RunPublishStatus.PENDING, run.getPublishStatus());
        assertBranches(Map.of("main", "main"));
    }

    @Test
    void debugRunCapturesSourceTreeBeforeRuntimeModelChanges() {
        modelRequiringReplacement();
        var command = new CreateRunCommand(projectId, null, FLOW, "Implement", "run_console", "isolated_attempt_sessions",
                "local", null, null, true);
        var run = create(command, null);
        assertEquals("legacy", json.parse(run.getDebugFlowBaselineJson(), com.fasterxml.jackson.databind.JsonNode.class)
                .path("nodes").get(0).path("model").asText());
        assertEquals("model-a", json.parse(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst().getModel());
    }

    @Test
    void benchmarkCanLaunchDraftWithoutEnablingDebugMode() {
        flow.setStatus(FlowStatus.DRAFT);
        flow.setChecksum(null);
        var benchmark = new CreateRunCommand(projectId, null, FLOW, "Implement", "benchmark", "isolated_attempt_sessions",
                "local", null, null, false);
        try (var prepared = preparation.prepareBenchmarkRun(benchmark, owner)) {
            var run = prepared.persist();
            assertEquals(RunStatus.CREATED, run.getStatus());
            assertThat(run.isDebugMode()).isFalse();
            assertThat(run.isBenchmarkProtected()).isTrue();
            verify(created).insertRun(run, owner.workerId());
        }
        var ordinary = repositoriesCommand(null, List.of("main"), Map.of(), null, Map.of());
        assertThrows(ValidationException.class, () -> create(ordinary, null));
    }

    private RunEntity create(CreateRunCommand command, User user) {
        try (var prepared = preparation.prepareRun(command, user)) {
            return prepared.persist();
        }
    }

    private void publishedFlow(String metadata, String draftNode) {
        String yaml = HEADER + metadata + "nodes:\n" + draftNode + TERMINAL;
        flow = FlowVersion.builder().id(UUID.randomUUID()).flowId("my-flow").version("1.0").canonicalName(FLOW)
                .title("My flow").codingAgent("codex").status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .startNodeId("draft").flowYaml(yaml).checksum(ChecksumUtil.sha256(yaml)).build();
        when(flows.findFirstByCanonicalName(FLOW)).thenReturn(Optional.of(flow));
    }

    private void modelRequiringReplacement() {
        publishedFlow("", AI_NODE + "    model: legacy\n    execution_context: []\n");
    }

    private CreateRunCommand modelCommand(String launchSource, boolean confirm, List<RunModelReplacementEntry> confirmed) {
        return new CreateRunCommand(projectId, null, FLOW, "Implement", launchSource, "isolated_attempt_sessions",
                "local", null, null, Map.of(), List.of(), false, null, null, List.of("main"), Map.of(),
                null, Map.of(), "model-a", confirm, confirmed, List.of());
    }

    private CreateRunCommand repositoriesCommand(String targetBranch, List<String> aliases, Map<String, String> mapping,
            String flowAlias, Map<String, String> branches) {
        return new CreateRunCommand(projectId, targetBranch, FLOW, "Implement", "run_console", "isolated_attempt_sessions",
                "local", null, null, Map.of(), List.of(), false, null, null, aliases, mapping, flowAlias, branches);
    }

    private CreateRunCommand attachmentsCommand(List<UserFilePayload> files) {
        return new CreateRunCommand(projectId, null, FLOW, "Implement", "run_console", "isolated_attempt_sessions",
                "local", null, null, Map.of(), List.of(), false, null, null, List.of("main"), Map.of(), null,
                Map.of(), null, false, List.of(), files);
    }

    private void assertModelResolution(RunEntity run, String confirmation) {
        var resolution = json.parse(run.getModelResolutionJson(), com.fasterxml.jackson.databind.JsonNode.class);
        assertEquals(1, resolution.path("version").asInt());
        assertEquals("model-a", resolution.path("selected_model").asText());
        var replacement = resolution.path("replacements").get(0);
        assertEquals("draft", replacement.path("node_id").asText());
        assertEquals("legacy", replacement.path("configured_model").asText());
        assertEquals("model-a", replacement.path("effective_model").asText());
        assertEquals(confirmation, resolution.path("confirmation").asText());
        assertEquals("model-a", json.parse(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst().getModel());
        assertEquals("compatible", resolution.path("catalog").path("execution_profile_key").asText());
    }

    private ProjectRepositoryEntity repository(String alias, String branch) {
        return ProjectRepositoryEntity.builder().id(UUID.randomUUID()).projectId(projectId).alias(alias)
                .repoUrl("https://git.example.com/" + alias + ".git").defaultBranch(branch).build();
    }

    private void selectRepositories(ProjectRepositoryEntity... selected) {
        when(projectRepositories.findByProjectIdOrderByAliasAsc(projectId)).thenReturn(List.of(selected));
    }

    private void assertBranches(Map<String, String> branches) {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RunRepositoryEntity>> captor = ArgumentCaptor.forClass(List.class);
        verify(repositories).saveAll(captor.capture());
        var actual = captor.getValue().stream().collect(java.util.stream.Collectors.toMap(
                RunRepositoryEntity::getAlias, RunRepositoryEntity::getTargetBranch));
        assertEquals(branches, actual);
    }
}
