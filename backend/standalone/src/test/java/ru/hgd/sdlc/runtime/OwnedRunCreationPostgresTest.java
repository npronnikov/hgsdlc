package ru.hgd.sdlc.runtime;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpRuntimeAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.LaunchTicketStore;
import ru.hgd.sdlc.adapters.plugin.shared.MacOsProcessGroups;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.GateDecisionTxService;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerAdapter;
import ru.hgd.sdlc.application.execution.port.out.DebugContinuationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerDebugContinuation;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.result.StepResult;
import ru.hgd.sdlc.application.execution.service.OwnedAcpAttemptStart;
import ru.hgd.sdlc.application.execution.service.OwnedAcpClarification;
import ru.hgd.sdlc.application.execution.service.AiClarificationGateService;
import ru.hgd.sdlc.application.execution.service.AiNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.OwnedCommandNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.OwnedNodeStep;
import ru.hgd.sdlc.application.benchmark.BenchmarkGateOwnership.GateTarget;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkGateApproval;
import ru.hgd.sdlc.application.execution.service.OwnedHumanTakeover;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunCrashRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedStepTransitions;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.application.execution.service.OwnedRunStartupRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopHandler;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.OwnedRunManualRetry;
import ru.hgd.sdlc.application.execution.service.OwnedRunPublicationRetry;
import ru.hgd.sdlc.application.execution.service.DebugContinuationReceipts;
import ru.hgd.sdlc.application.execution.service.DebugContinuationService;
import ru.hgd.sdlc.application.execution.service.RoutedDebugContinuation;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.settings.mcp.CreateMcpServerSettingCommand;
import ru.hgd.sdlc.application.settings.mcp.McpSettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadState;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.worker.execution-profile-key=local", "catalog.seed.repo-url="
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeIntegrationTestConfig.class, OwnedRunCreationPostgresTest.RequirementsConfig.class})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class OwnedRunCreationPostgresTest extends RuntimeIntegrationTestBase {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    static Path volume;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrate(source);
        WorkerSchemaTestDatabase.setQueuePollInterval(source, Duration.ofHours(1));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
    }

    @TestConfiguration
    static class RequirementsConfig {
        @Bean
        @Primary
        OwnedRunAdmission.PlacementRequirements placementRequirements(WorkerSettingQueries settings) {
            // The manually registered owners model a separate compatible execution pool.
            var snapshot = new WorkerExecutionSettings(settings::findById);
            return () -> new OwnedRunAdmission.Requirements("compatible", snapshot.revision().orElseThrow(),
                    WorkerScheduleTimers.heartbeatStaleAfter(settings::findById));
        }

        @Bean
        @Primary
        RuntimeModelSelection placementModelSelection(AgentWorkspaceSettings agents, WorkerSettingQueries settings) {
            return new RuntimeModelSelection(agents, settings, "compatible");
        }
    }

    @Autowired WorkerRegistryRepository registry;
    @Autowired WorkerModelCatalogStore modelCatalog;
    @Autowired RuntimeModelSelection modelSelection;
    @Autowired OwnedRunAdmission.PlacementRequirements placementRequirements;
    @Autowired RunWorkerQueueRepository queue;
    @SpyBean RunWorkspaceBootstrap bootstrap;
    @Autowired OwnedBenchmarkGateApproval benchmarkApproval;
    @SpyBean WorkspacePort workspace;
    @SpyBean OwnedGateInputRepository gateInputFiles;
    @SpyBean GateDecisionTxService gateDecisionTransactions;
    @SpyBean RunNodeTransitionTxService nodeTransitions;
    @SpyBean OwnedRunWorkspaceTxService workspaceState;
    @Autowired PublishPipelineTxService publication;
    @Autowired RunPublishService runPublication;
    @Autowired RunRepositoryWorkspaceService publicationWorkspaces;
    @SpyBean RunBranchSyncService branchSync;
    @Autowired OwnedRunWorkspacePreparation preparation;
    @Autowired OwnedRunStartupRecovery startupRecovery;
    @Autowired OwnedRunCrashRecovery crashRecovery;
    @Autowired OwnedRunStopService stops;
    @Autowired OwnedRunStopFinalizer stopFinalizer;
    @Autowired OwnedHumanTakeover ownedTakeover;
    @Autowired OwnedRunManualRetry ownedRunManualRetry;
    @Autowired OwnedRunPublicationRetry ownedRunPublicationRetry;
    @SpyBean AiClarificationGateService clarifications;
    @SpyBean RevisitWorkspaceService revisitWorkspace;
    @SpyBean NodeExecutionTxService nodeTransactions;
    @SpyBean AcpProcessLifecyclePort acpProcesses;
    @Autowired ExecutionNodeExecutionRepository attempts;
    @Autowired OwnedCommandNodeExecutionService commandNodes;
    @Autowired AiNodeExecutionService aiNodes;
    @Autowired OwnedAcpAttemptStart defaultStarter;
    @Autowired OwnedAcpClarification defaultClarification;
    @Autowired TokenUsageCaptureService tokenUsage;
    @Autowired RunStepService steps;
    @Autowired OwnedStepTransitions stepTransitions;
    @Autowired CheckpointService checkpoints;
    @Autowired RunWorkspacePaths workspacePaths;
    @Autowired AcpProcessSettings acpProcessSettings;
    @Autowired AutowireCapableBeanFactory beans;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ApiKeyCommandUseCase apiKeys;
    @Autowired ProjectLaunchProfileService profiles;
    @Autowired McpSettingsService mcpSettings;
    @SpyBean OwnedRunCreationRepository ownedCreation;
    @SpyBean ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository runBindings;
    @SpyBean ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService externalBindings;
    @SpyBean HookDispatchService hooks;
    @MockBean RunWorkerAdapter workerTransport;
    private UUID projectId;
    private String flow;
    private String token;
    private final String key = UUID.randomUUID().toString();
    private final byte[] original = "Первый\r\n".getBytes(StandardCharsets.UTF_8);

    private void useAcpFixture(OwnedAcpAttemptStart starter, OwnedAcpClarification clarification) {
        if (starter != null) {
            ReflectionTestUtils.setField(aiNodes, "starter", starter);
        }
        if (clarification != null) {
            ReflectionTestUtils.setField(aiNodes, "clarification", clarification);
        }
    }

    @AfterEach
    void restoreAcpFixture() {
        ReflectionTestUtils.setField(aiNodes, "starter", defaultStarter);
        ReflectionTestUtils.setField(aiNodes, "clarification", defaultClarification);
    }

    @BeforeEach
    void configureLaunch() throws Exception {
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM run_workers WHERE worker_id <> ?", "@Solo");
        String repo = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(volume, repo);
        projectId = createProject(repo).getId();
        flow = createPublishedFlow("worker-owned-create", terminalFlowFixtureYaml("worker-owned-create"), "complete")
                .getCanonicalName();
        token = loginFresh("admin", "admin");
    }

    @Test
    void assignsReadyWorkerAndReplaysCreatedResponseWhenOriginalResponseIsLost() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        registerWorker("worker-0", "incompatible", settingsRevision());
        registerWorker("worker-old-settings", "compatible", settingsRevision() - 1);
        var independentRead = new TransactionTemplate(transactions);
        independentRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            UUID id = call.getArgument(0);
            independentRead.executeWithoutResult(status -> {
                assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM run_input_files WHERE run_id = ?",
                        Integer.class, id));
                assertEquals(201, jdbcTemplate.queryForObject(
                        "SELECT response_status FROM idempotency_keys WHERE idempotency_key = ?", Integer.class, key));
            });
            return null;
        }).when(workerTransport).wake(any());
        String created = submit().andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertEquals(userRepository.findByUsername("admin").orElseThrow().getId(), receiptActor());
        UUID run = UUID.fromString(objectMapper.readTree(created).path("data").path("run_id").asText());
        var row = runRepository.findById(run).orElseThrow();
        assertEquals("CREATED", row.getStatus().name());
        assertEquals(tempDir.resolve("worker-pvc").resolve(worker.workerId()).resolve("runs").resolve(run.toString()).toString(),
                row.getWorkspaceRoot());
        assertEquals(worker.workerId(), jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?",
                String.class, run));
        assertEquals(1, count("run_repositories"));
        assertArrayEquals(original, jdbcTemplate.queryForObject("""
                SELECT content FROM run_input_files WHERE run_id = ? AND source_id = ? AND file_no = 0 AND gate_id IS NULL
                """, byte[].class, run, run));

        registry.beginDrain(worker);
        assertEquals(objectMapper.readTree(created).path("data"), objectMapper.readTree(
                submit().andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data"));
        assertEquals(1, count("runs"));
        verify(workerTransport).wake(run);
        assertFalse(Files.exists(volume.resolve("runs").resolve(run.toString())));
        assertFalse(Files.exists(tempDir.resolve("worker-pvc")));
    }

    @Test
    void normalOwnedRunPushesItsBranchAndOpensItsExternalGateOnce() throws Exception {
        String adapterId = createOwnedExternalGateAdmissionFlow();
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        var neighbor = registerWorker("worker-2", "different-profile", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("external_gate_bindings", Map.of("verify-ci", adapterId))))
                .path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var gateStep = queue.findOwnedRun(owner, runId).orElseThrow().fence();
        assertEquals("verify-ci", gateStep.nodeId());
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(new RunWork(runId, neighbor.workerId(), neighbor.incarnationId(),
                gateStep.resourceVersion(), gateStep.nodeId(), gateStep.attemptId())));

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(gateStep));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(gateStep));
        var parked = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.WAITING_EXTERNAL_GATE, parked.getStatus());
        assertEquals("DISPATCH_PENDING", jdbcTemplate.queryForObject("""
                SELECT g.status FROM external_gate_execution g JOIN node_executions n ON n.id=g.node_execution_id
                WHERE g.run_id=? AND n.status='WAITING_EXTERNAL_GATE' AND n.node_id='verify-ci'
                """, String.class, runId));
        verify(branchSync).pushWorkBranch(argThat(run -> runId.equals(run.getId())), any(), eq("origin"), eq(true));
    }

    @Test
    void savedFlowChecksumMismatchLeavesNoOwnedRunOrReceipt() throws Exception {
        registerWorker("worker-1", "compatible", settingsRevision());
        var saved = flowVersionRepository.findFirstByCanonicalName(flow).orElseThrow();
        jdbcTemplate.execute("TRUNCATE flows CASCADE");
        saved.setResourceVersion(0);
        saved.setChecksum("0".repeat(64));
        flowVersionRepository.saveAndFlush(saved);

        String response = submit().andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        String message = objectMapper.readTree(response).path("error").path("message").asText();
        assertTrue(message.contains("checksum") && message.contains(flow));
        assertEmptyAdmission();
    }

    @Test
    void noReadyWorkerLeavesNoRunInputOrReceiptAndAllowsRetry() throws Exception {
        submit().andExpect(status().isServiceUnavailable());
        assertEmptyAdmission();
        registerWorker("worker-1", "compatible", settingsRevision());
        submit().andExpect(status().isCreated());
    }

    private String createOwnedExternalGateAdmissionFlow() throws Exception {
        var adapter = beans.getBean(ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService.class);
        String adapterId = adapter.create(new ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService.CreateCommand(
                projectId, "jenkins", "Test Jenkins", """
                connection:
                  baseUrl: https://jenkins.example.test
                  username: test
                job:
                  path: test
                """, "test-token", true, ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING, null)).getId();
        flow = createPublishedFlow("owned-external-gate", """
                id: owned-external-gate
                version: "1.0"
                canonical_name: owned-external-gate@1.0
                title: Owned external gate
                start_node_id: prepare
                failure_node_id: done
                nodes:
                  - id: prepare
                    title: Prepare input
                    type: command
                    execution_context: []
                    instruction: printf ready
                    on_success:
                      transition: verify-ci
                  - id: verify-ci
                    title: Run external CI
                    type: external_gate
                    execution_context: []
                    adapter:
                      type: jenkins
                    on_success:
                      transition: done
                    on_rework:
                      transition: prepare
                      max_loop_count: 2
                      keep_changes: true
                      session_policy: new_session
                    on_timeout:
                      transition: done
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """, "prepare").getCanonicalName();
        return adapterId;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bindingFailureRollsBackOwnedAdmissionAndAllowsTheSameKeyToRetry(boolean externalGate) throws Exception {
        String adapterId = createOwnedExternalGateAdmissionFlow();
        registerWorker("worker-1", "compatible", settingsRevision());
        var options = Map.<String, Object>of("external_gate_bindings", Map.of("verify-ci", adapterId));
        if (externalGate) {
            doAnswer(call -> {
                assertEquals(1, count("runs"));
                UUID runId = call.getArgument(0);
                assertEquals(1, runBindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).size());
                throw new IllegalStateException("injected external gate binding failure");
            }).when(externalBindings).bindForRun(any(), any(), anyMap());
        } else {
            doAnswer(call -> {
                assertEquals(1, count("runs"));
                throw new IllegalStateException("injected repository binding failure");
            }).when(runBindings).saveAll(anyList());
        }
        submit(options).andExpect(status().isInternalServerError());
        assertEmptyAdmission();
        assertEquals(0, count("run_external_gate_binding"));
        assertEquals(0, count("audit_events"));
        reset(runBindings, externalBindings);
        UUID runId = UUID.fromString(createdData(submit(options)).path("run_id").asText());
        assertEquals(RunStatus.CREATED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(1, count("run_repositories"));
        assertEquals(1, count("run_external_gate_binding"));
        assertEquals(1L, auditEventRepository.countByRunId(runId));
    }

    @Test
    void concurrentOwnedAdmissionAndAdapterDeletionCannotLeaveAPartiallyBoundRun() throws Exception {
        String adapterId = createOwnedExternalGateAdmissionFlow();
        registerWorker("worker-1", "compatible", settingsRevision());
        var adapter = beans.getBean(ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService.class);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var create = pool.submit(() -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return submit(Map.of("external_gate_bindings", Map.of("verify-ci", adapterId)))
                        .andReturn().getResponse().getStatus();
            });
            var delete = pool.submit(() -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                try {
                    adapter.delete(projectId, adapterId);
                    return true;
                } catch (ru.hgd.sdlc.domain.shared.ConflictException inUse) {
                    return false;
                }
            });
            start.countDown();
            int status = create.get(15, TimeUnit.SECONDS);
            boolean deleted = delete.get(15, TimeUnit.SECONDS);
            boolean created = status == 201;
            if (!created) assertTrue(status == 400 || status == 409, "unexpected launch status " + status);
            assertNotEquals(created, deleted);
            assertEquals(created ? 1 : 0, count("runs"));
            assertEquals(created ? 1 : 0, count("run_external_gate_binding"));
            assertEquals(created ? 1 : 0, count("run_repositories"));
        }
    }

    @Test
    void failureInsertingSecondFileRollsBackRunAndReceiptAndSameKeyCanRetry() throws Exception {
        registerWorker("worker-1", "compatible", settingsRevision());
        OwnedRunCreationRepository target = AopTestUtils.getUltimateTargetObject(ownedCreation);
        doAnswer(call -> {
            UUID id = call.getArgument(0);
            assertEquals(1, count("run_input_files"));
            assertEquals(1, count("runs"));
            assertEquals(1, count("idempotency_keys"));
            jdbcTemplate.update("""
                    INSERT INTO run_input_files (run_id, source_id, file_no, file_name, content)
                    VALUES (?, ?, -1, ?, ?)
                    """, id, id, call.getArgument(2), (byte[]) call.getArgument(3));
            return null;
        }).when(target).insertLaunchFile(any(), eq(1), anyString(), any(byte[].class));

        submit().andExpect(status().isInternalServerError());
        assertEmptyAdmission();
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE event_type = 'run_created'", Integer.class));

        reset(target);
        submit().andExpect(status().isCreated());
        assertEquals(2, count("run_input_files"));
        assertEquals(1, count("runs"));
        assertEquals(1, count("idempotency_keys"));
    }

    @Test
    void concurrentRequestsWithSameKeyShareOneAssignmentAndReceipt() throws Exception {
        registerWorker("worker-1", "compatible", settingsRevision());
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        Callable<JsonNode> launch = () -> {
            ready.countDown();
            assertTrue(start.await(10, TimeUnit.SECONDS));
            var response = submit().andExpect(status().isCreated()).andReturn().getResponse();
            return objectMapper.readTree(response.getContentAsString()).path("data");
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(launch);
            var second = pool.submit(launch);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            assertEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
        assertEquals(1, count("runs"));
        assertEquals(2, count("run_input_files"));
        assertEquals(1, count("idempotency_keys"));
        verify(workerTransport, times(1)).wake(any());
    }

    @Test
    void externalLaunchCreatesOwnedRunAndRechecksKeyScopeBeforeReplay() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var apiKey = apiKeys.createApiKey("C3 test", Instant.now().plus(Duration.ofHours(1)),
                Set.of(projectId.toString()), "test", ru.hgd.sdlc.domain.auth.ApiKeyActor.system());
        byte[] body = objectMapper.writeValueAsBytes(Map.of("project_id", projectId, "flow_canonical_name", flow,
                "feature_request", "start from external API", "publish_mode", "local"));
        var request = post("/api/external/v1/runs/launch")
                .header("Authorization", "ApiKey " + apiKey.plaintext())
                .header("Idempotency-Key", key).contentType("application/json").content(body);
        var accepted = systemLaunchData(mockMvc.perform(request));
        var run = UUID.fromString(accepted.path("run_id").asText());
        assertEquals(apiKey.key().getId(), jdbcTemplate.queryForObject(
                "SELECT api_key_id FROM runs WHERE id = ?", UUID.class, run));
        assertEquals(worker.workerId(), jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?",
                String.class, run));
        assertEquals("external_api", runRepository.findById(run).orElseThrow().getLaunchSource().apiValue());
        String scopedKey = apiKey.key().getId() + "/" + key;
        assertEquals(201, jdbcTemplate.queryForObject(
                "SELECT response_status FROM idempotency_keys WHERE idempotency_key = ?", Integer.class, scopedKey));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key = ?", UUID.class, scopedKey));

        assertTrue(registry.beginDrain(worker));
        assertEquals(accepted, systemLaunchData(mockMvc.perform(request)));

        apiKeys.updateApiKeyProjects(apiKey.key().getId(), Set.of(UUID.randomUUID().toString()));
        mockMvc.perform(request).andExpect(status().isForbidden());
        assertEquals(1, count("runs"));
        verify(workerTransport).wake(run);
    }

    @Test
    void profileLaunchReplaysWithCurrentShareAccessAfterVersionChanges() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var profile = profiles.upsert(projectId, new ProjectLaunchProfileService.UpsertCommand(
                "Product profile", flow, "main", "local", "require_all_gates", Map.of(), null), admin);
        var shared = profiles.setProductOwnerAccess(projectId, profile.id(), true, "main",
                profile.resourceVersion(), admin);
        var owner = createTeamUser("c3-profile-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER,
                Project.DEFAULT_TEAM_ID);
        var request = post("/api/projects/{projectId}/launch-profiles/{profileId}/runs", projectId, profile.id())
                .header("Authorization", "Bearer " + loginFresh(owner.getUsername(), "test"))
                .header("Idempotency-Key", key).contentType("application/json")
                .content(objectMapper.writeValueAsBytes(Map.of("feature_request", "launch profile",
                        "expected_resource_version", shared.resourceVersion())));
        var accepted = createdData(mockMvc.perform(request));
        UUID run = UUID.fromString(accepted.path("run_id").asText());
        assertEquals("product_ui", runRepository.findById(run).orElseThrow().getLaunchSource().apiValue());
        assertEquals(201, receiptStatus());
        assertEquals(owner.getId(), receiptActor());

        assertTrue(registry.beginDrain(worker));
        var edited = profiles.setProductOwnerAccess(projectId, profile.id(), true, "main",
                shared.resourceVersion(), admin);
        assertNotEquals(shared.resourceVersion(), edited.resourceVersion());
        assertEquals(accepted, createdData(mockMvc.perform(request)));

        profiles.setProductOwnerAccess(projectId, profile.id(), false, null, edited.resourceVersion(), admin);
        mockMvc.perform(request).andExpect(status().isNotFound());
        assertEquals(1, count("runs"));
        verify(workerTransport).wake(run);
    }

    @Test
    void projectRunCreationBindsReceiptToAuthenticatedAccount() throws Exception {
        registerWorker("worker-1", "compatible", settingsRevision());
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var body = objectMapper.writeValueAsBytes(Map.of("flow_canonical_name", flow,
                "feature_request", "launch project run", "publish_mode", "local",
                "ai_session_mode", "isolated_attempt_sessions"));
        var request = post("/api/projects/{projectId}/runs", projectId)
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key).contentType("application/json").content(body);
        var accepted = createdData(mockMvc.perform(request));
        assertEquals(admin.getId(), receiptActor());
        assertEquals(accepted, createdData(mockMvc.perform(request)));
        assertEquals(1, count("runs"));
    }

    @Test
    void scheduleTriggerLocksWorkerBeforeScheduleAndWakesWithCommittedAssignment() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID scheduleId = createSchedule();
        var independentRead = new TransactionTemplate(transactions);
        independentRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            UUID run = call.getArgument(0);
            independentRead.executeWithoutResult(status -> {
                assertEquals(worker.workerId(), jdbcTemplate.queryForObject("SELECT worker_id FROM runs WHERE id = ?",
                        String.class, run));
                assertEquals(run, jdbcTemplate.queryForObject("SELECT last_run_id FROM run_schedules WHERE id = ?",
                        UUID.class, scheduleId));
            });
            return null;
        }).when(workerTransport).wake(any());
        UUID run;
        try (var pool = Executors.newSingleThreadExecutor()) {
            var trigger = new TransactionTemplate(transactions).execute(status -> {
                assertEquals(worker.workerId(), jdbcTemplate.queryForObject(
                        "SELECT worker_id FROM run_workers WHERE worker_id = ? FOR UPDATE", String.class, worker.workerId()));
                var pending = pool.submit(() -> mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                                .header("Authorization", "Bearer " + token))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

                await().atMost(Duration.ofSeconds(10)).until(() -> Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                        SELECT EXISTS (
                            SELECT 1 FROM pg_stat_activity
                            WHERE wait_event_type = 'Lock' AND query LIKE 'SELECT worker_id FROM run_workers%'
                        )
                        """, Boolean.class)));
                assertEquals(scheduleId, jdbcTemplate.queryForObject(
                        "SELECT id FROM run_schedules WHERE id = ? FOR UPDATE NOWAIT", UUID.class, scheduleId));
                return pending;
            });
            run = UUID.fromString(objectMapper.readTree(trigger.get(15, TimeUnit.SECONDS)).path("data").path("last_run_id").asText());
        }
        var persisted = runRepository.findById(run).orElseThrow();
        assertEquals(scheduleId, persisted.getScheduleId());
        var inserted = org.mockito.ArgumentCaptor.forClass(ru.hgd.sdlc.domain.execution.RunEntity.class);
        verify(AopTestUtils.<OwnedRunCreationRepository>getUltimateTargetObject(ownedCreation))
                .insertRun(inserted.capture(), eq(worker.workerId()));
        assertNotNull(inserted.getValue().getScheduledFor());
        assertEquals(inserted.getValue().getScheduledFor(), persisted.getScheduledFor());
        verify(workerTransport).wake(run);
    }

    private UUID createSchedule() throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(Map.of("project_id", projectId, "target_branch", "main",
                "flow_canonical_name", flow, "feature_request", "schedule", "ai_session_mode",
                "isolated_attempt_sessions", "publish_mode", "local", "cron_expr", "0 */30 * * * *",
                "timezone", "UTC", "overlap_strategy", "skip"));
        var result = mockMvc.perform(post("/api/run-schedules").header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return UUID.fromString(objectMapper.readTree(result.getContentAsString()).path("data").path("id").asText());
    }

    @Test
    void workerUsesAllPinnedCommitsAfterUpstreamRewriteAndRefusesAMissingPin() throws Exception {
        Path main = initGitRemoteRepo(tempDir.resolve("upstream-main"));
        Path second = initGitRemoteRepo(tempDir.resolve("upstream-other"));
        projectId = createProject(main.toUri().toString()).getId();
        var now = OffsetDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO project_repositories
                    (id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version)
                VALUES (?, ?, 'other', ?, 'main', ?, ?, 0)
                """, UUID.randomUUID(), projectId, second.toUri().toString(), now, now);
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var accepted = createdData(submit(Map.of(
                "repository_aliases", List.of("other", "main"), "flow_repository_alias", "main")));
        UUID runId = UUID.fromString(accepted.path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        Path root = Path.of(run.getWorkspaceRoot());
        String mainSha = runFixtureCommand(main, "git", "rev-parse", "refs/heads/main");
        String secondSha = runFixtureCommand(second, "git", "rev-parse", "refs/heads/main");

        var plan = bootstrap.prepareCheckoutPlan(work, run);
        assertEquals(Map.of("main", mainSha, "other", secondSha), plan.baseShas());
        assertTrue(Files.isRegularFile(root.resolve(".hgsdlc/checkout-plan.json")));
        assertFalse(Files.exists(root.resolve("main/README.md")));
        assertFalse(Files.exists(root.resolve("other/README.md")));
        rewriteBranch(main);
        rewriteBranch(second);
        Files.move(second, second.resolveSibling("offline.git"));

        var restarted = beans.createBean(RunWorkspaceBootstrap.class);
        assertEquals(plan, restarted.prepareCheckoutPlan(work, run));
        Files.delete(root.resolve(".hgsdlc/checkout-plan.json"));
        assertEquals(plan, restarted.prepareCheckoutPlan(work, run));
        restarted.checkoutFromPlan(work, run, plan);
        assertEquals(mainSha, runFixtureCommand(root.resolve("main"), "git", "rev-parse", "HEAD"));
        assertEquals(secondSha, runFixtureCommand(root.resolve("other"), "git", "rev-parse", "HEAD"));
        assertEquals("CREATED", runRepository.findById(runId).orElseThrow().getStatus().name());

        runFixtureCommand(root.resolve("other"), "git", "update-ref", "-d", "refs/hgsdlc/launch-base");
        assertThrows(NodeFailureException.class, () -> restarted.prepareCheckoutPlan(work, run));
    }

    @Test
    void workerPublishesReadyWithDurableTextAndOfficeInputsAndRejectsChangedContext() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        byte[] word = officeFile(Map.of("word/document.xml", """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body><w:p><w:r><w:t>Worker launch document</w:t></w:r></w:p></w:body>
                </w:document>
                """));
        byte[] excel = officeFile(Map.of("xl/workbook.xml", """
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheets><sheet name="Data" sheetId="1"/></sheets>
                </workbook>
                """, "xl/worksheets/sheet1.xml", """
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData><row r="1"><c r="A1"><v>7</v></c></row></sheetData>
                </worksheet>
                """));
        var accepted = createdData(submit(Map.of("user_files", List.of(
                attachment("notes.txt", original), attachment("notes.docx", word), attachment("data.xlsx", excel)))));
        UUID runId = UUID.fromString(accepted.path("run_id").asText());
        var root = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot());
        var checked = new AtomicBoolean();
        var dispatcher = new OwnedRunDispatcher(worker, queue, () -> true, Runnable::run, dispatch -> {
            switch (dispatch.stage()) {
                case CREATED -> assertTrue(preparation.prepare(dispatch.fence()));
                case QUEUED -> {
                    preparation.requireInitialReady(dispatch.fence());
                    checked.set(true);
                }
                default -> fail("Unexpected stage " + dispatch.stage());
            }
        }, stopped -> fail("Run was not stopped"));

        assertFalse(Files.exists(root));
        dispatcher.wake(runId);
        assertTrue(checked.get());
        var prepared = runRepository.findById(runId).orElseThrow();
        assertEquals("QUEUED", prepared.getStatus().name());
        assertTrue(Files.isRegularFile(root.resolve(".hgsdlc/workspace-ready.json")));
        var paths = objectMapper.readTree(prepared.getContextFileManifestJson());
        assertEquals(3, paths.size());
        assertEquals("Первый\n", Files.readString(root.resolve(".hgsdlc/user_ctx/notes.txt")));
        assertTrue(Files.readString(root.resolve(".hgsdlc/user_ctx/notes.docx.md")).contains("Worker launch document"));
        assertTrue(Files.readString(root.resolve(".hgsdlc/user_ctx/Data.data.csv")).contains("7"));
        assertArrayEquals(word, jdbcTemplate.queryForObject(
                "SELECT content FROM run_input_files WHERE run_id = ? AND file_no = 1", byte[].class, runId));
        assertArrayEquals(excel, jdbcTemplate.queryForObject(
                "SELECT content FROM run_input_files WHERE run_id = ? AND file_no = 2", byte[].class, runId));
        assertEquals(runFixtureCommand(root.resolve("main"), "git", "rev-parse", "HEAD"), jdbcTemplate.queryForObject(
                "SELECT base_head_sha FROM run_repositories WHERE run_id = ? AND alias = 'main'", String.class, runId));

        Files.writeString(root.resolve(".hgsdlc/user_ctx/notes.txt"), "changed");
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertThrows(NodeFailureException.class, () -> preparation.requireInitialReady(queued));
        assertFalse(preparation.prepare(queued));
        assertEquals("changed", Files.readString(root.resolve(".hgsdlc/user_ctx/notes.txt")));
    }

    @Test
    void missingTargetBranchFailsTheOwnedCreatedRun() throws Exception {
        Path remote = initGitRemoteRepo(tempDir.resolve("missing-target-branch"));
        projectId = createProject(remote.toUri().toString()).getId();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        runFixtureCommand(remote, "git", "update-ref", "-d", "refs/heads/main");

        assertFalse(preparation.prepare(work));

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals("FAILED", failed.getStatus().name());
        assertEquals("CHECKOUT_FAILED", failed.getErrorCode());
        assertNotNull(failed.getFinishedAt());
        assertTrue(queue.findDispatchable(worker, runId).isEmpty());
    }

    @Test
    void transientCheckoutFailureCanRecoverBeforeTheRunFails() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        doThrow(new NodeFailureException("CHECKOUT_FAILED", "Temporary Git failure"))
                .doCallRealMethod().when(bootstrap).checkoutFromPlan(eq(work), any(), any());

        assertTrue(preparation.prepare(work));
        assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void workerResolvesLostReadinessResponseAgainstPrimary(boolean committed) throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var accepted = createdData(submit());
        UUID runId = UUID.fromString(accepted.path("run_id").asText());
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        OwnedRunWorkspaceTxService tx = AopTestUtils.getUltimateTargetObject(workspaceState);
        var disconnected = new IllegalStateException("Injected readiness connection loss");
        doAnswer(call -> {
            boolean published = (boolean) call.callRealMethod();
            assertTrue(published);
            if (!committed) {
                throw disconnected;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    throw disconnected;
                }
            });
            return published;
        }).when(tx).publishWorkspaceReady(eq(work), any());

        if (committed) {
            assertTrue(preparation.prepare(work));
        } else {
            assertSame(disconnected, assertThrows(IllegalStateException.class, () -> preparation.prepare(work)));
            var stillCreated = runRepository.findById(runId).orElseThrow();
            assertEquals("CREATED", stillCreated.getStatus().name());
            assertEquals(work.resourceVersion(), stillCreated.getResourceVersion());
            assertNull(jdbcTemplate.queryForObject("SELECT base_head_sha FROM run_repositories WHERE run_id = ?",
                    String.class, runId));
            Path plan = Path.of(stillCreated.getWorkspaceRoot()).resolve(".hgsdlc/checkout-plan.json");
            String originalPlan = Files.readString(plan);
            reset(tx);
            assertTrue(preparation.prepare(work));
            assertEquals(originalPlan, Files.readString(plan));
        }
        var queued = queue.findOwnedRun(worker, runId).orElseThrow();
        assertEquals("QUEUED", queued.status().name());
        assertEquals(work.resourceVersion() + 1, queued.fence().resourceVersion());
        preparation.requireInitialReady(queued.fence());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'workspace_prepared'",
                Integer.class, runId));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopDuringCheckoutPreventsPreparationOutcome(boolean checkoutFails) throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var accepted = createdData(submit());
        UUID runId = UUID.fromString(accepted.path("run_id").asText());
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var checkout = new CountDownLatch(1);
        var continueCheckout = new CountDownLatch(1);
        doAnswer(call -> {
            checkout.countDown();
            assertTrue(continueCheckout.await(10, TimeUnit.SECONDS));
            if (checkoutFails) {
                throw new NodeFailureException("CHECKOUT_FAILED", "Checkout interrupted by Stop");
            }
            return call.callRealMethod();
        }).when(bootstrap).checkoutFromPlan(eq(work), any(), any());

        try (var pool = Executors.newSingleThreadExecutor()) {
            var pending = pool.submit(() -> preparation.prepare(work));
            try {
                assertTrue(checkout.await(10, TimeUnit.SECONDS));
                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                        .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
            } finally {
                continueCheckout.countDown();
            }
            assertFalse(pending.get(15, TimeUnit.SECONDS));
        }
        assertEquals("STOPPING", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertNull(jdbcTemplate.queryForObject("SELECT base_head_sha FROM run_repositories WHERE run_id = ?",
                String.class, runId));
    }

    @ParameterizedTest
    @EnumSource(StartOutcome.class)
    void acpPromptRequiresTheExactCommittedAttempt(StartOutcome outcome) throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        var created = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertTrue(preparation.prepare(created));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var attemptId = UUID.randomUUID();
        var next = NodeExecutionEntity.builder().id(attemptId).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(1).build();
        var root = Path.of(run.getWorkspaceRoot());
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), AcpRuntimeSnapshots.node(node), AcpRuntimeSnapshots.attempt(next), "qwen", root, root.resolve("prompt.md"),
                null, null, "requested", run.getAiSessionMode(), null, null, null, null, List.of(), List.of(), null);
        var acp = mock(AcpRuntimePort.class);
        var selected = new AcpModelSelection("requested", "effective", "selected");
        var discarded = new AtomicBoolean();
        when(acp.prepareNodeTurn(request)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals(0, count("node_executions"));
            if (outcome == StartOutcome.STOPPED) {
                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                        .andExpect(status().isAccepted());
            }
            return new AcpPreparedTurn("session-1", selected, () -> {
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
                var row = jdbcTemplate.queryForMap("""
                        SELECT agent_session_id, effective_model, pre_attempt_sha, checkpoint_ref
                        FROM node_executions WHERE id = ?
                        """, attemptId);
                assertEquals("session-1", row.get("agent_session_id"));
                assertEquals("effective", row.get("effective_model"));
                try {
                    assertEquals(row.get("pre_attempt_sha"), runFixtureCommand(root.resolve("main"),
                            "git", "rev-parse", (String) row.get("checkpoint_ref")));
                    assertEquals("# Runtime integration test", runFixtureCommand(root.resolve("main"),
                            "git", "show", row.get("pre_attempt_sha") + ":README.md"));
                } catch (java.io.IOException exception) {
                    throw new java.io.UncheckedIOException(exception);
                }
                return new AcpTurnResult("session-1", selected, "end_turn", "done");
            }, () -> {}, () -> discarded.set(true));
        });
        doCallRealMethod().when(acp).prompt(any());

        var start = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);
        if (outcome == StartOutcome.ROLLED_BACK || outcome == StartOutcome.COMMIT_ACK_LOST) {
            NodeExecutionTxService tx = AopTestUtils.getUltimateTargetObject(nodeTransactions);
            doAnswer(call -> {
                boolean recorded = (boolean) call.callRealMethod();
                assertTrue(recorded);
                if (outcome == StartOutcome.ROLLED_BACK) {
                    throw new IllegalStateException("Start transaction rolled back");
                }
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        throw new IllegalStateException("Lost start acknowledgement");
                    }
                });
                return true;
            }).when(tx).recordStart(eq(queued), any(), any());
        }
        if (outcome == StartOutcome.ROLLED_BACK) {
            assertThrows(IllegalStateException.class, () -> start.execute(queued, run, next, () -> new OwnedAcpAttemptStart.PreparedInvocation(request, null, null)));
            assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals(0, count("node_executions"));
            assertTrue(discarded.get());
            verify(acp, never()).prompt(any());
            return;
        }

        var result = start.execute(queued, run, next, () -> new OwnedAcpAttemptStart.PreparedInvocation(request, null, null));
        if (outcome == StartOutcome.STOPPED) {
            assertTrue(result.isEmpty());
            assertTrue(discarded.get());
            assertEquals("STOPPING", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals(0, count("node_executions"));
            verify(acp, never()).prompt(any());
        } else {
            assertEquals("done", result.orElseThrow().result().text());
            assertEquals(attemptId, result.orElseThrow().work().attemptId());
            verify(acp).prompt(any());
            assertFalse(discarded.get());
            assertEquals(1, count("node_executions"));
            var work = result.orElseThrow().work();
            if (outcome == StartOutcome.STOPPED_AFTER_PROMPT) {
                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                        .andExpect(status().isAccepted());
                assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.completeOwnedNode(work, "on_success", "{}"));
                assertEquals("STOPPING", runRepository.findById(runId).orElseThrow().getStatus().name());
                assertEquals("RUNNING", jdbcTemplate.queryForObject(
                        "SELECT status FROM node_executions WHERE id = ?", String.class, attemptId));
                return;
            }

            if (outcome == StartOutcome.REPLACED_AFTER_PROMPT) {
                var replacement = new Identity(worker.workerId(), UUID.randomUUID());
                var registered = registry.findByWorkerId(worker.workerId()).orElseThrow().registration();
                assertTrue(registry.replaceStarting(new Registration(replacement, registered.endpoint(),
                        registered.workspaceRoot(), registered.executionProfileKey(), registered.capacity()),
                        worker.incarnationId()));
                assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.completeOwnedNode(work, "on_success", "{}"));
                assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
                return;
            }

            if (outcome == StartOutcome.FAILED_WITH_ROUTE || outcome == StartOutcome.FAILED_WITH_LIVE_WRITERS) {
                String error = outcome == StartOutcome.FAILED_WITH_LIVE_WRITERS
                        ? "ACP_COMPLETION_STOP_UNCONFIRMED" : "AGENT_OUTPUT_INVALID";
                assertEquals(StepResult.FAILURE_RECORDED, stepTransitions.finishOwnedFailure(work, new ru.hgd.sdlc.application.execution.exception.NodeFailureException(
                        error, "Agent could not complete its attempt", "node_execution_failed", Map.of())));
                assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.finishOwnedFailure(work, new ru.hgd.sdlc.application.execution.exception.NodeFailureException(
                        error, "Duplicate result", "node_execution_failed", Map.of())));
                var failed = runRepository.findById(runId).orElseThrow();
                assertEquals(error, failed.getErrorCode());
                assertEquals(outcome == StartOutcome.FAILED_WITH_ROUTE ? "QUEUED" : "FAILED", failed.getStatus().name());
                assertEquals(outcome == StartOutcome.FAILED_WITH_ROUTE ? "complete" : "build", failed.getCurrentNodeId());
                assertEquals("FAILED", jdbcTemplate.queryForObject(
                        "SELECT status FROM node_executions WHERE id = ?", String.class, attemptId));
                assertEquals(1, jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM audit_events WHERE run_id = ? AND node_execution_id = ?
                        AND event_type = 'node_execution_failed'
                        """, Integer.class, runId, attemptId));
                return;
            }

            assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> stepTransitions.completeOwnedNode(work, "unknown_route", "{}"));
            assertEquals("RUNNING", jdbcTemplate.queryForObject(
                    "SELECT status FROM node_executions WHERE id = ?", String.class, attemptId));
            assertEquals("build", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
            if (outcome == StartOutcome.COMPLETION_ROLLED_BACK) {
                assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(transactions).execute(
                        status -> stepTransitions.completeOwnedNode(work, "on_success", "{}")));
                RunNodeTransitionTxService tx = AopTestUtils.getUltimateTargetObject(nodeTransitions);
                doAnswer(call -> {
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    assertTrue((boolean) call.callRealMethod());
                    throw new IllegalStateException("Completion transaction rolled back");
                }).when(tx).completeOwnedNode(work, "on_success", "{}");
                assertThrows(IllegalStateException.class, () -> stepTransitions.completeOwnedNode(work, "on_success", "{}"));
                assertEquals("RUNNING", jdbcTemplate.queryForObject(
                        "SELECT status FROM node_executions WHERE id = ?", String.class, attemptId));
                assertEquals("build", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
                assertEquals(0, jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM audit_events WHERE run_id = ? AND node_execution_id = ?
                        AND event_type IN ('node_execution_succeeded', 'transition_applied')
                        """, Integer.class, runId, attemptId));
                return;
            }
            assertEquals(StepResult.ROUTED, stepTransitions.completeOwnedNode(work, "on_success", "{}"));
            assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.completeOwnedNode(work, "on_success", "{}"));
            var nextRun = runRepository.findById(runId).orElseThrow();
            assertEquals("QUEUED", nextRun.getStatus().name());
            assertEquals("complete", nextRun.getCurrentNodeId());
            assertEquals("SUCCEEDED", jdbcTemplate.queryForObject(
                    "SELECT status FROM node_executions WHERE id = ?", String.class, attemptId));
            assertEquals("{}", jdbcTemplate.queryForObject(
                    "SELECT step_summary_json FROM node_executions WHERE id = ?", String.class, attemptId));
            assertEquals(2, jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM audit_events WHERE run_id = ? AND node_execution_id = ?
                    AND event_type IN ('node_execution_succeeded', 'transition_applied')
                    """, Integer.class, runId, attemptId));
        }
    }

    @Test
    void ownedAiStartBuildsTheNormalPromptAndCommitsItsClarificationBaselineBeforePrompt() throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(1).build();
        var acp = mock(AcpRuntimePort.class);
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
            AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
            assertTrue(Files.isRegularFile(request.promptPath()));
            assertEquals(1, request.clarificationTurn().turnNo());
            assertEquals(0, count("node_executions"));
            return new AcpPreparedTurn("prepared-session", null, () -> {
                var recorded = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
                assertEquals("prepared-session", recorded.getAgentSessionId());
                assertNotNull(recorded.getCheckpointRef());
                assertNotNull(recorded.getClarificationStateJson());
                assertEquals(1, jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM audit_events WHERE node_execution_id = ? AND event_type = 'prompt_package_built'
                        """, Integer.class, attempt.getId()));
                return new AcpTurnResult("prepared-session", null, "end_turn", "normal prompt");
            }, () -> {});
        });
        doCallRealMethod().when(acp).prompt(any());
        var starter = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);

        var result = starter.execute(queued, run, attempt, () -> aiNodes.prepareOwnedTurn(run, node, attempt));
        var started = result.orElseThrow();
        assertEquals("normal prompt", started.result().text());
        var startedRun = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.RUNNING, startedRun.getStatus());
        assertNull(startedRun.getQueuedAt());
        assertNull(startedRun.getQueuedReason());
        var stdout = Files.writeString(Path.of(run.getWorkspaceRoot()).resolve("usage.jsonl"), """
                {"type":"token_usage","usage":{"input_tokens":8,"output_tokens":5,"total_tokens":13}}
                """);
        var recorded = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
        tokenUsage.captureOwnedAiTurn(started.work(), recorded, "qwen", stdout, null, 0, 1, 0, 0);
        var withUsage = runRepository.findById(runId).orElseThrow();
        assertEquals(13, objectMapper.readTree(withUsage.getTokenUsageJson()).path("total_tokens").asInt());
        assertEquals(13, objectMapper.readTree(attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow()
                .getTokenUsageJson()).path("total_tokens").asInt());
        assertEquals(started.work(), queue.findOwnedRun(worker, runId).orElseThrow().fence());
        assertEquals(StepResult.ROUTED, stepTransitions.completeOwnedNode(started.work(), "on_success", "{}"));
        Files.writeString(stdout, """
                {"type":"token_usage","usage":{"input_tokens":18,"output_tokens":5,"total_tokens":23}}
                """);
        tokenUsage.captureOwnedAiTurn(started.work(), recorded, "qwen", stdout, null, 0, 1, 0, 0);
        assertEquals(13, objectMapper.readTree(runRepository.findById(runId).orElseThrow()
                .getTokenUsageJson()).path("total_tokens").asInt());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE node_execution_id = ? AND event_type = 'token_usage_captured'
                """, Integer.class, attempt.getId()));
    }

    @ParameterizedTest
    @EnumSource(AiSummaryOutcome.class)
    void ownedAiHonorsTheStepSummarySchemaAndStop(AiSummaryOutcome expected) throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(1).build();
        var acp = mock(AcpRuntimePort.class);
        boolean repairRequested = expected == AiSummaryOutcome.REPAIRED || expected == AiSummaryOutcome.REPAIR_STOP_UNCONFIRMED;
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> new AcpPreparedTurn("summary-session", null, () -> {
            if (expected == AiSummaryOutcome.STOPPED) {
                try {
                    mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                            .andExpect(status().isAccepted());
                } catch (Exception ex) {
                    throw new AssertionError(ex);
                }
            }
            if (expected == AiSummaryOutcome.PROMPT_FAILED) {
                throw new AcpRuntimeException("TRANSIENT_AGENT_ERROR", "Prompt failed after durable attempt start");
            }
            boolean invalid = expected == AiSummaryOutcome.INVALID || repairRequested;
            String actions = invalid ? "true" : "[\"generated output\"]";
            return new AcpTurnResult("summary-session", null, "end_turn", """
                    STEP_SUMMARY:
                    ```json
                    {"step_id":"build","attempt":1,"status":"success","actions":%s}
                    ```
                    """.formatted(actions));
        }, () -> {}, () -> {}, repairRequested ? turn -> {
            assertEquals(2, turn.turnNo());
            assertTrue(turn.reply().contains("step-summary.json"));
            return new AcpPreparedTurn("summary-session", null, () -> {
                assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
                assertEquals(1, count("node_executions"));
                if (expected == AiSummaryOutcome.REPAIR_STOP_UNCONFIRMED) {
                    throw new AcpRuntimeException("ACP_COMPLETION_STOP_UNCONFIRMED", "The correction still has writers");
                }
                return new AcpTurnResult("summary-session", null, "end_turn", """
                        STEP_SUMMARY:
                        ```json
                        {"step_id":"build","attempt":1,"status":"success","actions":["corrected output"]}
                        ```
                        """);
            }, () -> {});
        } : null));
        doCallRealMethod().when(acp).prompt(any());
        var starter = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);
        useAcpFixture(starter, null);

        boolean stopped = expected == AiSummaryOutcome.STOPPED;
        boolean invalid = expected == AiSummaryOutcome.INVALID;
        boolean promptFailed = expected == AiSummaryOutcome.PROMPT_FAILED;
        StepResult expectedResult = switch (expected) {
            case VALID, REPAIRED -> StepResult.ROUTED;
            case INVALID, REPAIR_STOP_UNCONFIRMED -> StepResult.FAILURE_RECORDED;
            case STOPPED -> StepResult.NO_CONFIRMED_ADVANCE;
            case PROMPT_FAILED -> StepResult.RETRY_QUEUED;
        };
        assertEquals(expectedResult, aiNodes.execute(new OwnedNodeStep(queued, run, node, attempt)));
        var actual = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
        assertEquals(expected.attemptStatus, actual.getStatus().name());
        var after = runRepository.findById(runId).orElseThrow();
        boolean writersRemain = expected == AiSummaryOutcome.REPAIR_STOP_UNCONFIRMED;
        assertEquals(stopped || promptFailed || writersRemain ? "build" : "complete", after.getCurrentNodeId());
        assertEquals(stopped ? "STOPPING" : writersRemain ? "FAILED" : "QUEUED", after.getStatus().name());
        String errorCode = invalid ? "NODE_SUMMARY_VALIDATION_FAILED" : null;
        assertEquals(writersRemain ? "ACP_COMPLETION_STOP_UNCONFIRMED" : errorCode, after.getErrorCode());
        if (promptFailed) {
            assertEquals("TRANSIENT_AGENT_ERROR", actual.getErrorCode());
            assertFalse(actual.getCurrentLine());
        }
        if (expected == AiSummaryOutcome.VALID || expected == AiSummaryOutcome.REPAIRED) {
            String action = expected == AiSummaryOutcome.REPAIRED ? "corrected output" : "generated output";
            assertEquals(action, objectMapper.readTree(actual.getStepSummaryJson()).path("actions").get(0).asText());
        }
        if (expected == AiSummaryOutcome.REPAIRED) {
            verify(acp, times(2)).prompt(any());
            verify(acp).prepareNodeTurn(any());
            assertEquals(1, count("node_executions"));
        }
    }

    private enum AiSummaryOutcome {
        VALID("SUCCEEDED"), INVALID("FAILED"), STOPPED("RUNNING"), PROMPT_FAILED("FAILED"),
        REPAIRED("SUCCEEDED"), REPAIR_STOP_UNCONFIRMED("FAILED");

        private final String attemptStatus;

        AiSummaryOutcome(String attemptStatus) {
            this.attemptStatus = attemptStatus;
        }
    }

    @ParameterizedTest
    @EnumSource(AiReworkPolicy.class)
    void ownedAiSelfReworkUsesItsCurrentAttemptAndSelectedSession(AiReworkPolicy policy) throws Exception {
        boolean keepChanges = policy != AiReworkPolicy.ISOLATED_RESTORE_REUSE;
        String sessionPolicy = switch (policy) {
            case ISOLATED_KEEP_NEW, SHARED_KEEP_RESET -> "session_policy: new_session";
            case ISOLATED_RESTORE_REUSE -> "session_policy: resume_previous_session";
            case SHARED_KEEP_SESSION -> "";
        };
        flow = createPublishedFlow("owned-ai-rework", """
                id: owned-ai-rework
                version: "1.0"
                canonical_name: owned-ai-rework@1.0
                title: Owned AI rework
                status: published
                start_node_id: build
                failure_node_id: complete
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: dynamic
                    instruction: Prepare the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                    on_failure: {transition: complete}
                    on_rework:
                      transition: build
                      max_loop_count: 2
                      keep_changes: %s
                      %s
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(keepChanges, sessionPolicy),
                "build").getCanonicalName();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        boolean shared = policy == AiReworkPolicy.SHARED_KEEP_SESSION || policy == AiReworkPolicy.SHARED_KEEP_RESET;
        String sessionMode = shared ? "shared_run_session" : "isolated_attempt_sessions";
        UUID runId = UUID.fromString(createdData(submit(Map.of("ai_session_mode", sessionMode))).path("run_id").asText());
        boolean reuseSession = policy == AiReworkPolicy.SHARED_KEEP_SESSION || policy == AiReworkPolicy.ISOLATED_RESTORE_REUSE;
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var readme = Path.of(run.getWorkspaceRoot()).resolve("main/README.md");
        String original = Files.readString(readme);
        var acp = mock(AcpRuntimePort.class);
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
            AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
            boolean initial = request.execution().attemptNo() == 1;
            var expectedOp = initial || !reuseSession ? AcpSessionOperation.NEW_SESSION : AcpSessionOperation.LOAD_SESSION;
            assertEquals(expectedOp, request.sessionOperation());
            assertEquals(expectedOp == AcpSessionOperation.LOAD_SESSION ? "original-session" : null, request.sessionId());
            String session = initial || reuseSession ? "original-session" : "new-session";
            int attemptNo = request.execution().attemptNo();
            return new AcpPreparedTurn(session, null, () -> {
                if (initial) {
                    try {
                        Files.writeString(readme, "first attempt edit");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                }
                return new AcpTurnResult(session, null, "end_turn", """
                        STEP_SUMMARY:
                        ```json
                        {"step_id":"build","attempt":%d,"status":"success","actions":[],"route":"%s",
                         "rework_instruction":"Refine the result"}
                        ```
                        """.formatted(attemptNo, initial ? "on_rework" : "on_success"));
            }, () -> {});
        });
        doCallRealMethod().when(acp).prompt(any());
        var starter = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);
        useAcpFixture(starter, null);

        for (int attemptNo = 1; attemptNo <= 2; attemptNo++) {
            var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals("build", queued.nodeId());
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                    .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(attemptNo).build();
            assertEquals(attemptNo == 1 ? StepResult.REVISITED : StepResult.ROUTED,
                    aiNodes.execute(new OwnedNodeStep(queued, runRepository.findById(runId).orElseThrow(), node, attempt)));
            var recorded = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
            assertEquals("SUCCEEDED", recorded.getStatus().name());
            assertEquals(attemptNo == 2, recorded.getCurrentLine());
            if (attemptNo == 1) {
                assertEquals(keepChanges ? "first attempt edit" : original, Files.readString(readme));
                assertEquals(1, jdbcTemplate.queryForObject("""
                        SELECT count(*) FROM audit_events WHERE node_execution_id = ? AND event_type = 'revisit_requested'
                        """, Integer.class, attempt.getId()));
            }
        }
        var after = runRepository.findById(runId).orElseThrow();
        assertEquals("complete", after.getCurrentNodeId());
        if (shared) {
            assertEquals(reuseSession ? "original-session" : "new-session", after.getRunSessionId());
        }
    }

    private enum AiReworkPolicy {
        ISOLATED_KEEP_NEW, ISOLATED_RESTORE_REUSE, SHARED_KEEP_SESSION, SHARED_KEEP_RESET
    }

    @Test
    void forceShutdownDuringRetryRestoreLeavesTheAttemptForShutdownReconciliation() throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(1).build();
        var checkpoint = checkpoints.preparePreAttemptCheckpoint(run, attempt);
        var plan = new NodeExecutionTxService.AttemptPlan(attempt.getId(), "ai", 1, checkpoint);
        var session = new NodeExecutionTxService.SessionRef("shutdown-retry", null, null, null);
        assertTrue(nodeTransactions.recordStart(queued, plan, session));
        var running = nodeTransactions.findCommittedStart(queued, plan, session).orElseThrow();
        var activities = new RunActivityRegistry();
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            activities.closeAdmission();
            throw new IllegalStateException("Checkpoint restore interrupted during shutdown");
        }).when(revisitWorkspace).restoreCheckpoint(any(), any());
        var previous = ReflectionTestUtils.getField(stepTransitions, "ownedActivities");
        var beans = new StaticListableBeanFactory();
        beans.addBean("runActivities", activities);
        ReflectionTestUtils.setField(stepTransitions, "ownedActivities", beans.getBeanProvider(RunActivityRegistry.class));
        try {
            var failure = new ru.hgd.sdlc.application.execution.exception.NodeFailureException(
                    "TRANSIENT_AGENT_ERROR", "Transient agent error", false);
            assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.finishOwnedFailure(running, failure));
            assertEquals(RunStatus.RUNNING, runRepository.findStatusById(runId).orElseThrow());
        } finally {
            ReflectionTestUtils.setField(stepTransitions, "ownedActivities", previous);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ownedAiRetryRestoresItsCheckpointAndUsesTheConfiguredRetryLimit(boolean sharedSession) throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("ai_session_mode",
                sharedSession ? "shared_run_session" : "isolated_attempt_sessions"))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var earlier = persistEarlierSucceededAttempt(runId, "build");
        var failure = new ru.hgd.sdlc.application.execution.exception.NodeFailureException(
                "TRANSIENT_AGENT_ERROR", "Agent reported a transient error", false);
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return call.callRealMethod();
        }).when(acpProcesses).stop(runId, "restore checkpoint before AI retry");
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            return call.callRealMethod();
        }).when(revisitWorkspace).restoreCheckpoint(any(), any());
        var tx = AopTestUtils.<RunNodeTransitionTxService>getUltimateTargetObject(nodeTransitions);
        doAnswer(call -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return call.callRealMethod();
        }).when(tx).queueOwnedRetry(any(), any(), anyString(), anyString(), anyString(), any(), any());
        for (int attemptNo = 2; attemptNo <= 3; attemptNo++) {
            var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals("build", queued.nodeId());
            var run = runRepository.findById(runId).orElseThrow();
            var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                    .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(attemptNo).build();
            var checkpoint = checkpoints.preparePreAttemptCheckpoint(run, attempt);
            var plan = new NodeExecutionTxService.AttemptPlan(attempt.getId(), "ai", attemptNo, checkpoint);
            var session = new NodeExecutionTxService.SessionRef(
                    sharedSession ? "shared-retry-session" : "isolated-" + attemptNo, null, null, null);
            assertTrue(nodeTransactions.recordStart(queued, plan, session));
            var running = nodeTransactions.findCommittedStart(queued, plan, session).orElseThrow();
            assertTrue(running.resourceVersion() > queued.resourceVersion());
            if (sharedSession) {
                assertEquals("shared-retry-session", runRepository.findById(runId).orElseThrow().getRunSessionId());
            }
            Path readme = Path.of(run.getWorkspaceRoot()).resolve("main/README.md");
            Files.writeString(readme, "uncommitted edit from attempt " + attemptNo);
            assertEquals(attemptNo == 2 ? StepResult.RETRY_QUEUED : StepResult.FAILURE_RECORDED,
                    stepTransitions.finishOwnedFailure(running, failure));
            var failed = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
            assertEquals("FAILED", failed.getStatus().name());
            assertEquals("TRANSIENT_AGENT_ERROR", failed.getErrorCode());
            assertEquals(checkpoint.sha(), failed.getPreAttemptSha());
            assertEquals(checkpoint.ref(), failed.getCheckpointRef());
            assertEquals(attemptNo == 3, failed.getCurrentLine());
            if (attemptNo == 2) {
                assertEquals("# Runtime integration test", Files.readString(readme).trim());
                assertEquals(StepResult.NO_CONFIRMED_ADVANCE, stepTransitions.finishOwnedFailure(running, failure));
                assertEquals(attempt.getId(), jdbcTemplate.queryForObject("""
                        SELECT node_execution_id FROM audit_events WHERE run_id=? AND event_type='workspace_rollback_applied'
                        """, UUID.class, runId));
            }
        }
        var earlierAfterRetry = attempts.findById(earlier.getId()).orElseThrow();
        verify(acpProcesses).stop(runId, "restore checkpoint before AI retry");
        verify(revisitWorkspace).restoreCheckpoint(any(), any());
        verify(tx).queueOwnedRetry(any(), any(), anyString(), anyString(), anyString(), any(), any());
        assertEquals(NodeExecutionStatus.SUCCEEDED, earlierAfterRetry.getStatus());
        assertTrue(Boolean.TRUE.equals(earlierAfterRetry.getCurrentLine()));
        var finished = runRepository.findById(runId).orElseThrow();
        assertEquals("complete", finished.getCurrentNodeId());
        assertEquals("QUEUED", finished.getStatus().name());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'node_auto_retry_scheduled'
                """, Integer.class, runId));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'node_auto_retry_exhausted'
                """, Integer.class, runId));
    }

    private NodeExecutionEntity persistEarlierSucceededAttempt(UUID runId, String nodeId) {
        var now = Instant.now();
        return attempts.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(nodeId)
                .nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .startedAt(now.minusSeconds(1)).finishedAt(now).build());
    }

    @Test
    void ownedShellUsesTheExistingCommandHandlerOnlyAfterItsAttemptCommits() throws Exception {
        flow = createPublishedFlow("owned-command", """
                id: owned-command
                version: "1.0"
                canonical_name: owned-command@1.0
                title: Owned command
                status: published
                start_node_id: build
                nodes:
                  - id: build
                    title: Build
                    type: command
                    routing_type: static
                    instruction: printf 'worker command' > owned-output.txt
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "build").getCanonicalName();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var candidate = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(queued.nodeId()).nodeKind("command").attemptNo(1).build();
        var output = Path.of(run.getWorkspaceRoot()).resolve("main/owned-output.txt");

        assertTrue(commandNodes.invokeOwned(queued, run, node, candidate).isEmpty());
        assertFalse(Files.exists(output));
        var marker = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/workspace-ready.json");
        byte[] manifest = Files.readAllBytes(marker);
        Files.writeString(marker, "{}");
        var rejected = assertThrows(ru.hgd.sdlc.application.execution.support.NodeFailureException.class,
                () -> steps.processOwnedTickStep(queued));
        assertEquals("WORKSPACE_NOT_READY", rejected.getErrorCode());
        assertFalse(Files.exists(output));
        assertEquals(0, count("node_executions"));
        Files.write(marker, manifest);
        var failStart = new AtomicBoolean(true);
        NodeExecutionTxService tx = AopTestUtils.getUltimateTargetObject(nodeTransactions);
        doAnswer(call -> {
            boolean recorded = (boolean) call.callRealMethod();
            assertTrue(recorded);
            if (failStart.getAndSet(false)) {
                throw new IllegalStateException("Start transaction rolled back");
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    throw new IllegalStateException("Lost shell start acknowledgement");
                }
            });
            return true;
        }).when(tx).recordStart(eq(queued), any(), isNull());
        assertThrows(IllegalStateException.class, () -> steps.processOwnedTickStep(queued));
        assertFalse(Files.exists(output));
        assertEquals(0, count("node_executions"));

        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queued));
        assertEquals("worker command", Files.readString(output));
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        assertEquals(1, count("node_executions"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ownedApprovalGateUsesTheNormalReviewContractAndGateMode(boolean skip) throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var options = skip ? Map.<String, Object>of("gate_mode", "skip_all_gates") : Map.<String, Object>of();
        UUID runId = UUID.fromString(createdData(submit(options)).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var ready = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(ready));
        var review = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals("review", review.nodeId());

        assertEquals(skip ? Outcome.ADVANCED : Outcome.PAUSED, steps.processOwnedTickStep(review));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(review));
        var run = runRepository.findById(runId).orElseThrow();
        String attemptStatus = jdbcTemplate.queryForObject("""
                SELECT status FROM node_executions WHERE run_id = ? AND node_id = 'review'
                """, String.class, runId);
        if (skip) {
            assertEquals("QUEUED", run.getStatus().name());
            assertEquals("complete", run.getCurrentNodeId());
            assertEquals("SUCCEEDED", attemptStatus);
            assertEquals(0, count("gate_instances"));
            return;
        }

        assertEquals("WAITING_GATE", run.getStatus().name());
        assertEquals("WAITING_GATE", attemptStatus);
        var gate = jdbcTemplate.queryForMap("""
                SELECT status, gate_kind, assignee_role, payload_json, node_execution_id
                  FROM gate_instances WHERE run_id = ?
                """, runId);
        assertEquals("AWAITING_ASSIGNEE_DECISION", gate.get("status"));
        assertEquals("HUMAN_APPROVAL", gate.get("gate_kind"));
        assertEquals("TEAM_MEMBER", gate.get("assignee_role"));
        var payload = objectMapper.readTree(gate.get("payload_json").toString());
        assertEquals("role_review_v1", payload.path("human_approval_contract").asText());
        assertEquals("QA", payload.path("reviewers").get(0).asText());
        UUID activeAttempt = queue.findOwnedRun(worker, runId).orElseThrow().fence().attemptId();
        assertEquals(activeAttempt, gate.get("node_execution_id"));
    }

    @ParameterizedTest
    @EnumSource(ApprovalCommitScenario.class)
    void ownedApprovalCommitsExpectedMetadataAndPreservesRuntimeFiles(ApprovalCommitScenario scenario) throws Exception {
        flow = createOwnedApprovalFlow(scenario == ApprovalCommitScenario.EMPTY ? "printf ''" : "printf 'review content' > review.txt");
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        UUID gateId = openApprovalGate(owner, runId);
        var run = runRepository.findById(runId).orElseThrow();
        Path root = Path.of(run.getWorkspaceRoot());
        Path repo = root.resolve("main");
        Path displayArtifact = root.resolve(".hgsdlc/nodes/review/attempt-1/summary.md");
        Files.createDirectories(displayArtifact.getParent());
        Files.writeString(displayArtifact, "Display-only artifact must remain outside the commit");
        String headBefore = runFixtureCommand(repo, "git", "rev-parse", "HEAD");

        var delivery = List.of(UUID.randomUUID());
        when(hooks.enqueue(runId, WebhookEvent.GATE_DECIDED)).thenReturn(delivery);
        var committedState = new ArrayList<String>();
        doAnswer(call -> {
            var read = new TransactionTemplate(transactions);
            read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            read.executeWithoutResult(status -> {
                var persisted = runRepository.findById(runId).orElseThrow();
                committedState.add(persisted.getStatus().name());
                committedState.add(jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id=?", String.class, gateId));
                committedState.add(persisted.getCurrentNodeId());
            });
            return null;
        }).when(hooks).deliver(delivery);
        var version = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id=?", Long.class, gateId);
        submitApproval(gateId, UUID.randomUUID().toString(), objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", version, "comment", scenario.comment))).andExpect(status().isAccepted());
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        verify(hooks, times(1)).deliver(delivery);
        assertEquals(List.of("QUEUED", "APPROVED", "complete"), committedState);

        assertNotEquals(headBefore, runFixtureCommand(repo, "git", "rev-parse", "HEAD"));
        assertEquals("hgdlc(approve): gate=" + gateId + " run=" + runId,
                runFixtureCommand(repo, "git", "log", "-1", "--pretty=%s"));
        String body = runFixtureCommand(repo, "git", "log", "-1", "--pretty=%B");
        assertTrue(body.contains("Approved-By: admin"));
        String marker = "HGSDLC-Approval-Operation: " + runId + ":" + gateId + ":direct";
        assertTrue(body.lines().anyMatch(marker::equals));
        if (scenario == ApprovalCommitScenario.NORMALIZED) {
            assertTrue(body.contains("Gate-Comment:\nLine 1\nLine 2\nLine 3"));
        } else if (scenario == ApprovalCommitScenario.BLANK) {
            assertFalse(body.contains("Gate-Comment:"));
        } else if (scenario == ApprovalCommitScenario.LONG) {
            int begin = body.indexOf("Gate-Comment:\n");
            int end = body.indexOf("\n\n" + marker, begin);
            assertTrue(begin >= 0 && end > begin);
            assertEquals("X".repeat(400), body.substring(begin + "Gate-Comment:\n".length(), end).trim());
        }
        var files = runFixtureCommand(repo, "git", "show", "--name-only", "--pretty=format:", "HEAD").lines()
                .filter(name -> !name.isBlank()).toList();
        if (scenario == ApprovalCommitScenario.EMPTY) {
            assertTrue(files.isEmpty());
        } else {
            assertTrue(files.contains("review.txt"), files.toString());
        }
        assertTrue(files.stream().noneMatch(name -> name.startsWith(".hgsdlc/")));
        assertTrue(Files.exists(displayArtifact));
    }

    private enum ApprovalCommitScenario {
        NORMALIZED("Line 1\r\nLine 2\rLine 3"), BLANK("   "), LONG("X".repeat(1200)), EMPTY("Approve");

        private final String comment;

        ApprovalCommitScenario(String comment) {
            this.comment = comment;
        }
    }

    private UUID openApprovalGate(Identity owner, UUID runId) {
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        return jdbcTemplate.queryForObject("SELECT id FROM gate_instances WHERE run_id=?", UUID.class, runId);
    }

    @Test
    void ownedIdeTakeoverPushesWorkBranchAndRejectsAnUnchangedRemoteHead() throws Exception {
        flow = createOwnedApprovalFlow();
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        UUID gateId = openApprovalGate(owner, runId);
        var actor = userRepository.findByUsername("admin").orElseThrow();
        var version = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id=?", Long.class, gateId);
        var started = ownedTakeover.start(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new StartTakeoverCommand(version, "Take over in IDE", "ide", UUID.randomUUID()), actor);
        assertEquals(RunStatus.HUMAN_TAKEOVER, started.run().getStatus());
        assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, started.gate().getStatus());
        var payload = gatePayload(gateId);
        assertEquals(started.run().getWorkBranch(), payload.path("takeover_branch").asText());
        assertEquals("origin", payload.path("takeover_remote_name").asText());
        String baseSha = payload.path("takeover_base_head_sha").asText();
        assertFalse(baseSha.isBlank());
        Path repo = Path.of(started.run().getWorkspaceRoot(), "main");
        assertEquals(baseSha, runFixtureCommand(repo, "git", "ls-remote", "--heads", "origin",
                started.run().getWorkBranch()).split("\\s+")[0]);

        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class, () ->
                ownedTakeover.complete(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                        new CompleteTakeoverCommand(started.gate().getResourceVersion(), "Continue flow", null, false,
                                TakeoverCompletionMode.APPROVE_AND_CONTINUE, UUID.randomUUID()), actor));
        assertEquals(RunStatus.HUMAN_TAKEOVER, runRepository.findStatusById(runId).orElseThrow());
        assertEquals("TAKEOVER_IN_PROGRESS", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id=?",
                String.class, gateId));
    }

    @ParameterizedTest
    @EnumSource(value = GateStatus.class, names = {"AWAITING_ASSIGNEE_DECISION", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void ownedAssigneeTakeoverRoundTripPreservesOriginAndReviewHistory(GateStatus origin) throws Exception {
        flow = createOwnedApprovalFlow();
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        UUID gateId = openApprovalGate(owner, runId);
        if (origin == GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION) {
            var reviewer = createTeamUser("takeover-qa", "test", ru.hgd.sdlc.domain.auth.TeamRole.QA,
                    ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
            long version = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id=?", Long.class, gateId);
            var startedReview = mockMvc.perform(post("/api/runtime/gates/{gateId}/start-review", gateId)
                            .header("Authorization", "Bearer " + token).contentType("application/json")
                            .content(objectMapper.writeValueAsString(Map.of("expected_gate_version", version,
                                    "initial_verdict", "APPROVE", "client_request_id", UUID.randomUUID().toString()))))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            long cycleVersion = objectMapper.readTree(startedReview).path("data").path("cycle").path("version").asLong();
            mockMvc.perform(post("/api/runtime/gates/{gateId}/review-decision", gateId)
                            .header("Authorization", "Bearer " + loginFresh(reviewer.getUsername(), "test"))
                            .contentType("application/json").content(objectMapper.writeValueAsString(Map.of(
                                    "expected_cycle_version", cycleVersion, "verdict", "REWORK", "reviewer_role", "QA",
                                    "comment", "Needs changes", "client_request_id", UUID.randomUUID().toString()))))
                    .andExpect(status().isOk());
        }
        assertEquals(origin.name(), jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id=?", String.class, gateId));
        var cycleIds = jdbcTemplate.queryForList("SELECT id FROM gate_review_cycles WHERE gate_id=?", UUID.class, gateId);
        var actor = userRepository.findByUsername("admin").orElseThrow();
        long version = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id=?", Long.class, gateId);
        var first = ownedTakeover.start(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new StartTakeoverCommand(version, "Take over", "local", UUID.randomUUID()), actor);
        var firstPayload = gatePayload(gateId);
        assertEquals(origin.name(), firstPayload.path("takeover").path("origin_approval_phase").asText());
        assertTrue(firstPayload.hasNonNull("takeover_snapshot_commit_sha"));
        assertEquals("Take over", firstPayload.path("takeover_comment").asText());

        var returned = ownedTakeover.complete(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new CompleteTakeoverCommand(first.gate().getResourceVersion(), "Back to gate", null, true,
                        TakeoverCompletionMode.RETURN_TO_GATE, UUID.randomUUID()), actor);
        assertEquals(origin, returned.gate().getStatus());
        assertReviewHistoryPreserved(gateId, cycleIds);
        var completedPayload = gatePayload(gateId);
        assertTrue(completedPayload.hasNonNull("takeover_completed_at"));
        assertEquals("Back to gate", completedPayload.path("takeover_complete_comment").asText());

        var next = ownedTakeover.start(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new StartTakeoverCommand(returned.gate().getResourceVersion(), "   ", "local", UUID.randomUUID()), actor);
        var secondPayload = gatePayload(gateId);
        assertNotEquals(firstPayload.path("takeover_session_id"), secondPayload.path("takeover_session_id"));
        for (String field : List.of("takeover_completed_by", "takeover_completed_at", "takeover_completion_mode",
                "takeover_completed_repositories", "takeover_remote_head_sha", "takeover_complete_comment",
                "takeover_snapshot_commit_sha", "takeover_comment", "takeover_repository_base_head_shas")) {
            assertFalse(secondPayload.has(field), field);
        }
        assertEquals("role_review_v1", secondPayload.path("human_approval_contract").asText());
        assertEquals("TEAM_MEMBER", secondPayload.path("assignee_role").asText());
        assertEquals("TEAM_MEMBER", next.gate().getAssigneeRole());
        assertEquals("QA", secondPayload.path("reviewers").get(0).asText());
        assertEquals(origin.name(), secondPayload.path("takeover").path("origin_approval_phase").asText());
        assertEquals(firstPayload.path("review_base_head_shas"), secondPayload.path("review_base_head_shas"));
        assertReviewHistoryPreserved(gateId, cycleIds);

        var approved = ownedTakeover.complete(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new CompleteTakeoverCommand(next.gate().getResourceVersion(), "Complete", null, true,
                        TakeoverCompletionMode.APPROVE_AND_CONTINUE, UUID.randomUUID()), actor);
        assertEquals(GateStatus.APPROVED, approved.gate().getStatus());
        assertEquals("role_review_v1", gatePayload(gateId).path("human_approval_contract").asText());
        assertReviewHistoryPreserved(gateId, cycleIds);
    }

    @Test
    void ownedTakeoverApprovalPreservesRunArtifactForFollowingNode() throws Exception {
        String flowId = "gate-takeover-preserve-run-artifacts";
        flow = createPublishedFlow(flowId, takeoverPreserveRunArtifactsFlowYaml(flowId), "write-plan").getCanonicalName();
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        for (String phase : List.of("write-plan", "review-plan")) {
            var work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review-plan".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id=?", runId);
        UUID gateId = (UUID) gate.get("id");
        var run = runRepository.findById(runId).orElseThrow();
        Path artifact = Path.of(run.getWorkspaceRoot(), ".hgsdlc/nodes/write-plan/attempt-1/implementation-plan.md");
        String originalArtifact = Files.readString(artifact);
        assertTrue(originalArtifact.contains("plan for takeover"));
        var actor = userRepository.findByUsername("admin").orElseThrow();
        var started = ownedTakeover.start(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new StartTakeoverCommand(((Number) gate.get("resource_version")).longValue(), "Take over locally", "local",
                        UUID.randomUUID()), actor);
        ownedTakeover.complete(queue.findOwnedRun(owner, runId).orElseThrow().fence(), gateId,
                new CompleteTakeoverCommand(started.gate().getResourceVersion(), "Continue flow", null, true,
                        TakeoverCompletionMode.APPROVE_AND_CONTINUE, UUID.randomUUID()), actor);
        var continued = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, continued.getStatus());
        assertEquals("apply-plan", continued.getCurrentNodeId());
        assertEquals(originalArtifact, Files.readString(artifact));
    }

    private String takeoverPreserveRunArtifactsFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Takeover Preserve Run Artifacts Flow
                description: Ensure takeover completion does not delete run-scoped artifacts
                status: published
                start_node_id: write-plan
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: write-plan
                    title: Write Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "plan for takeover" > implementation-plan.md
                    produced_artifacts:
                      - scope: run
                        path: implementation-plan.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: review-plan
                    on_failure:
                      transition: complete

                  - id: review-plan
                    title: Review Plan
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review the plan.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: apply-plan
                    on_rework:
                      transition: write-plan
                    assignee: TEAM_MEMBER

                  - id: apply-plan
                    title: Apply Plan
                    type: command
                    checkpoint_before_run: false
                    execution_context:
                      - type: artifact_ref
                        node_id: write-plan
                        path: implementation-plan.md
                        scope: run
                        required: true
                        modifiable: false
                        transfer_mode: by_ref
                    instruction: |
                      echo "apply plan"
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private void assertReviewHistoryPreserved(UUID gateId, List<UUID> cycles) {
        assertEquals(cycles, jdbcTemplate.queryForList("SELECT id FROM gate_review_cycles WHERE gate_id=?", UUID.class, gateId));
        for (UUID cycle : cycles) {
            assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM gate_review_slots WHERE review_cycle_id=?",
                    Integer.class, cycle));
        }
    }

    @Test
    void ownedTakeoverReturnsToReviewWithItsNewHeadAndOriginalDiffBaseline() throws Exception {
        flow = createOwnedApprovalFlow();
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var opened = jdbcTemplate.queryForMap("SELECT id, resource_version, payload_json FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) opened.get("id");
        long version = ((Number) opened.get("resource_version")).longValue();
        var original = objectMapper.readTree(opened.get("payload_json").toString());
        var actor = userRepository.findByUsername("admin").orElseThrow();
        var startRequest = UUID.randomUUID();
        var started = ownedTakeover.start(queue.findOwnedRun(owner, runId).orElseThrow().fence(),
                gateId, new StartTakeoverCommand(version, null, "local", startRequest), actor);
        assertEquals(RunStatus.HUMAN_TAKEOVER, started.run().getStatus());
        assertEquals(startRequest.toString(), gatePayload(gateId).path("takeover_session_id").asText());

        Path repo = Path.of(started.run().getWorkspaceRoot(), "main");
        Files.writeString(repo.resolve("takeover.txt"), "first change");
        runFixtureCommand(repo, "git", "add", "takeover.txt");
        runFixtureCommand(repo, "git", "-c", "user.name=Review Fixture", "-c", "user.email=review@example.test",
                "commit", "-m", "Change during takeover");
        String head = runFixtureCommand(repo, "git", "rev-parse", "HEAD");
        Files.writeString(repo.resolve("takeover.txt"), "worktree edit after commit");
        var completionRequest = UUID.randomUUID();
        var returned = ownedTakeover.complete(queue.findOwnedRun(owner, runId).orElseThrow().fence(),
                gateId, new CompleteTakeoverCommand(started.gate().getResourceVersion(), null, null, true,
                        TakeoverCompletionMode.RETURN_TO_GATE, completionRequest), actor);
        assertEquals(RunStatus.WAITING_GATE, returned.run().getStatus());
        var review = gatePayload(gateId);
        assertEquals(startRequest.toString(), review.path("takeover_session_id").asText());
        assertEquals(completionRequest.toString(), review.path("takeover_completion_request_id").asText());
        assertEquals(original.path("review_base_head_shas"), review.path("review_base_head_shas"));
        assertEquals(head, review.path("review_head_shas").path("main").asText());
        assertNotEquals(original.path("review_tree_shas"), review.path("review_tree_shas"));

        submitApproval(gateId, UUID.randomUUID().toString(), objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", returned.gate().getResourceVersion()))).andExpect(status().isAccepted());
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
    }

    @Test
    void acceptsOneApprovalWithItsOriginalReceiptWhileTheOwnerIsOffline() throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("""
                SELECT id, resource_version, node_execution_id FROM gate_instances WHERE run_id = ?
                """, runId);
        UUID gateId = (UUID) gate.get("id");
        UUID attemptId = (UUID) gate.get("node_execution_id");
        long gateVersion = ((Number) gate.get("resource_version")).longValue();
        var run = runRepository.findById(runId).orElseThrow();
        Path root = Path.of(run.getWorkspaceRoot());
        Path unavailable = Files.move(root, root.resolveSibling("offline-" + runId));
        jdbcTemplate.update("UPDATE run_workers SET state = 'UNREACHABLE' WHERE worker_id = ?", worker.workerId());
        var firstKey = UUID.randomUUID().toString();
        String request = objectMapper.writeValueAsString(Map.of("expected_gate_version", gateVersion,
                "comment", "Accepted approval", "reviewed_artifact_version_ids", List.of()));
        var ready = new CountDownLatch(2);
        var send = new CountDownLatch(1);
        Callable<JsonNode> approve = () -> {
            ready.countDown();
            assertTrue(send.await(10, TimeUnit.SECONDS));
            var response = submitApproval(gateId, firstKey, request).andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            return objectMapper.readTree(response).path("data");
        };
        JsonNode receipt;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(approve);
            var replay = executor.submit(approve);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            send.countDown();
            receipt = first.get(10, TimeUnit.SECONDS);
            assertEquals(receipt, replay.get(10, TimeUnit.SECONDS));
        }

        assertEquals("queued", receipt.path("next_run_status").asText());
        assertEquals("on_approve", receipt.path("transition").asText());
        UUID commandId = UUID.fromString(receipt.path("command_id").asText());
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertEquals("AWAITING_ASSIGNEE_DECISION", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_instances WHERE id = ?", String.class, gateId));
        assertEquals("WAITING_GATE", attempts.findByIdAndRunId(attemptId, runId).orElseThrow().getStatus().name());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM run_input_files WHERE gate_id = ?",
                Integer.class, gateId));
        var payload = objectMapper.readTree(jdbcTemplate.queryForObject(
                "SELECT payload_json FROM gate_instances WHERE id = ?", String.class, gateId));
        var commands = payload.path("worker_commands");
        assertEquals(1, commands.size());
        assertEquals("APPROVE", commands.get(0).path("kind").asText());
        assertEquals("ACCEPTED", commands.get(0).path("status").asText());
        assertEquals(commandId.toString(), commands.get(0).path("command_id").asText());
        assertEquals(attemptId.toString(), commands.get(0).path("attempt_id").asText());
        assertEquals("role_review_v1", payload.path("human_approval_contract").asText());
        assertFalse(Files.exists(root));
        assertEquals("review content", Files.readString(unavailable.resolve("main/review.txt")));

        mockMvc.perform(get("/api/gates/{gateId}/commands/{commandId}", gateId, commandId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("accepted"))
                .andExpect(jsonPath("$.data.command_id").value(commandId.toString()))
                .andExpect(jsonPath("$.data.request").doesNotExist())
                .andExpect(jsonPath("$.data.approval_identity").doesNotExist());
        mockMvc.perform(get("/api/gates/{gateId}/commands/{commandId}", gateId, UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/runs/{runId}", runId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current_gate.latest_command_id").value(commandId.toString()))
                .andExpect(jsonPath("$.data.current_gate.payload.worker_commands").doesNotExist());

        submitApproval(gateId, firstKey, request.replace("Accepted approval", "Changed response"))
                .andExpect(status().isConflict());
        submitApproval(gateId, UUID.randomUUID().toString(), request).andExpect(status().isConflict());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void automaticBenchmarkApprovalUsesOneOwnedCommandAndKeepsSystemAttribution(boolean draining) throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id=?", runId);
        var run = runRepository.findById(runId).orElseThrow();
        var benchmark = UUID.randomUUID();
        var definition = UUID.randomUUID();
        var basket = UUID.randomUUID();
        var caseId = UUID.randomUUID();
        jdbcTemplate.update("UPDATE runs SET launch_source='BENCHMARK', benchmark_protected=true WHERE id=?", runId);
        jdbcTemplate.update("""
                INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json,
                    created_by, created_at, updated_at)
                VALUES (?,?,?,'["main"]','test',now(),now())
                """, basket, run.getProjectId(), flow);
        jdbcTemplate.update("""
                INSERT INTO benchmarks(id, project_id, basket_id, config_json, created_by, created_at, updated_at)
                VALUES (?,?,?,'{}','test',now(),now())
                """, definition, run.getProjectId(), basket);
        jdbcTemplate.update("""
                INSERT INTO benchmark_runs(id, benchmark_id, basket_id, project_id, reference_flow, challenger_flow,
                    comparison_mode, gate_mode, status, config_json, created_by, created_at, started_at)
                VALUES (?,?,?,?,?,?,'SELF_FLOW','AUTOMATIC','RUNNING','{}','test',now(),now())
                """, benchmark, definition, basket, run.getProjectId(), flow, flow);
        jdbcTemplate.update("""
                INSERT INTO benchmark_run_cases(id, benchmark_run_id, ordinal, source_run_uuid, candidate_run_id,
                    candidate_run_uuid, source_manifest_json, feature_request, status, availability_status, worker_id)
                VALUES (?,?,1,?,?,?,'{}','review','RUNNING','HEALTHY',?)
                """, caseId, benchmark, UUID.randomUUID(), runId, runId, worker.workerId());
        var gateId = (UUID) gate.get("id");
        var target = new GateTarget(caseId, benchmark, runId, gateId,
                ((Number) gate.get("resource_version")).longValue(), GateKind.HUMAN_APPROVAL);
        var staleWorker = new Identity(worker.workerId(), UUID.randomUUID());

        assertThrows(RunWorkerUnavailableException.class, () -> benchmarkApproval.accept(target, staleWorker));
        jdbcTemplate.update("UPDATE benchmark_runs SET gate_mode='MANUAL' WHERE id=?", benchmark);
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                () -> benchmarkApproval.accept(target, worker));
        jdbcTemplate.update("UPDATE benchmark_runs SET gate_mode='AUTOMATIC' WHERE id=?", benchmark);

        if (draining) {
            assertTrue(registry.beginOperatorDrain(worker));
        }
        var commitSettings = beans.getBean(ru.hgd.sdlc.application.project.ProjectCommitSettingsService.class);
        commitSettings.update(run.getProjectId(), ru.hgd.sdlc.domain.project.GateCommitIdentityMode.PLATFORM_USER,
                commitSettings.get(run.getProjectId()).resourceVersion());
        var accepted = benchmarkApproval.accept(target, worker);
        assertEquals(202, accepted.status());
        assertEquals(gateId, accepted.body().gateId());
        assertEquals(runId, accepted.body().runId());
        assertEquals("on_approve", accepted.body().transition());
        assertEquals(accepted, benchmarkApproval.accept(target, worker));
        assertThrows(RunWorkerUnavailableException.class, () -> benchmarkApproval.accept(target, staleWorker));

        String scope = "benchmark_gate_approve:" + caseId + ":" + gateId;
        String key = UUID.nameUUIDFromBytes(scope.getBytes(StandardCharsets.UTF_8)).toString();
        var requestPayload = new LinkedHashMap<String, Object>();
        requestPayload.put("gate_id", gateId);
        requestPayload.put("candidate_id", runId);
        String canonical = ChecksumUtil.sha256(objectMapper.writeValueAsString(requestPayload));
        String legacy = ChecksumUtil.sha256(objectMapper.writeValueAsString(requestPayload.reversed()));
        assertNotEquals(canonical, legacy);
        assertEquals(canonical, jdbcTemplate.queryForObject("""
                SELECT request_hash FROM idempotency_keys WHERE scope=? AND idempotency_key=? AND response_status=202
                """, String.class, scope, key));
        assertEquals(1, jdbcTemplate.update("""
                UPDATE idempotency_keys SET request_hash=? WHERE scope=? AND idempotency_key=?
                """, legacy, scope, key));
        assertEquals(accepted, benchmarkApproval.accept(target, worker));

        assertEquals(Map.of("actor_type", "SYSTEM", "actor_id", "benchmark-system"), jdbcTemplate.queryForMap("""
                SELECT actor_type, actor_id FROM audit_events
                WHERE run_id=? AND gate_id=? AND event_type='gate_approval_accepted'
                """, runId, gateId));
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id=?", UUID.class, runId));
        assertEquals(1, gatePayload(gateId).path("worker_commands").size());
        var identity = objectMapper.treeToValue(gatePayload(gateId).path("worker_commands").get(0).path("approval_identity"),
                ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver.ApprovalIdentity.class);
        assertEquals(ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL, identity.mode());
        var queued = queue.findDispatchable(worker, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queued));
        var payload = gatePayload(gateId);
        assertEquals("APPLIED", payload.path("worker_commands").get(0).path("status").asText());
        assertEquals("SYSTEM", payload.path("decision_actor_type").asText());
        Path repository = Path.of(run.getWorkspaceRoot(), "main");
        assertTrue(runFixtureCommand(repository, "git", "log", "-1", "--format=%B").contains("Approved-By: benchmark-system"));
        assertEquals(List.of(identity.authorName(), identity.authorEmail(), identity.committerName(), identity.committerEmail()),
                runFixtureCommand(repository, "git", "show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD").lines().toList());
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(accepted, benchmarkApproval.accept(target, worker));
    }

    @Test
    void replacementWorkerFinishesApprovalAfterGitCommitAndLostTransition() throws Exception {
        flow = createOwnedApprovalFlow();
        var originalWorker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(originalWorker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(originalWorker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var request = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.get("resource_version"),
                "comment", "Accepted approval"));
        String key = UUID.randomUUID().toString();
        String accepted = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        var pending = queue.findOwnedRun(originalWorker, runId).orElseThrow().fence();
        Path repo = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main");
        String before = runFixtureCommand(repo, "git", "rev-parse", "HEAD");
        var attempted = new AtomicBoolean();
        doAnswer(call -> {
            if (!attempted.getAndSet(true)) {
                throw new IllegalStateException("Simulated failure before the approval transition");
            }
            return call.callRealMethod();
        }).when(AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(gateDecisionTransactions))
                .completeAcceptedGateApproval(any(), any(), any(), any(), any(), anyString());

        assertThrows(IllegalStateException.class, () -> steps.processOwnedTickStep(pending));
        String committed = runFixtureCommand(repo, "git", "rev-parse", "HEAD");
        assertNotEquals(before, committed);
        assertEquals(before, runFixtureCommand(repo, "git", "rev-parse", "HEAD^"));
        assertEquals("ACCEPTED", gatePayload(gateId).path("worker_commands").get(0).path("status").asText());

        var replacement = replaceOwnedInputWorker(originalWorker);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(pending));
        var resumed = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(resumed));

        assertEquals(committed, runFixtureCommand(repo, "git", "rev-parse", "HEAD"));
        assertEquals("APPROVED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?",
                String.class, gateId));
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        var run = runRepository.findById(runId).orElseThrow();
        assertEquals("QUEUED", run.getStatus().name());
        assertEquals("complete", run.getCurrentNodeId());
        var applied = gatePayload(gateId).path("worker_commands").get(0);
        assertEquals("APPLIED", applied.path("status").asText());
        UUID commandId = UUID.fromString(applied.path("command_id").asText());
        mockMvc.perform(get("/api/gates/{gateId}/commands/{commandId}", gateId, commandId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("applied"))
                .andExpect(jsonPath("$.data.finished_at").exists());
        mockMvc.perform(get("/api/runtime/gates/{gateId}/review", gateId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.final_decision.payload.worker_commands").doesNotExist());
        var replay = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(accepted).path("data"), objectMapper.readTree(replay).path("data"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void workerRequiresExplicitApprovalOfUpdatedReviewSnapshot(boolean editBeforeApproval) throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var request = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.get("resource_version"),
                "comment", "Accept the reviewed files"));
        Path repo = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main");
        String head = runFixtureCommand(repo, "git", "rev-parse", "HEAD");
        if (editBeforeApproval) {
            String baseHash = ChecksumUtil.sha256(Files.readString(repo.resolve("review.txt")));
            mockMvc.perform(put("/api/runs/{runId}/file", runId).queryParam("path", "main/review.txt")
                            .header("Authorization", "Bearer " + token).contentType("application/json")
                            .content(objectMapper.writeValueAsString(Map.of("base_hash", baseHash, "content", "different data"))))
                    .andExpect(status().isOk());
        }
        String key = UUID.randomUUID().toString();
        String accepted = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        if (!editBeforeApproval) Files.writeString(repo.resolve("review.txt"), "different data");

        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        assertEquals(head, runFixtureCommand(repo, "git", "rev-parse", "HEAD"));
        assertEquals("different data", Files.readString(repo.resolve("review.txt")));
        var command = gatePayload(gateId).path("worker_commands").get(0);
        assertEquals("CONFLICT", command.path("status").asText());
        assertEquals("WAITING_GATE", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        String replay = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(accepted).path("data"), objectMapper.readTree(replay).path("data"));
        submitApproval(gateId, UUID.randomUUID().toString(), request).andExpect(status().isConflict());

        long revisedVersion = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id = ?",
                Long.class, gateId);
        var revisedRequest = objectMapper.writeValueAsString(Map.of("expected_gate_version", revisedVersion,
                "comment", "Accept the updated files"));
        submitApproval(gateId, UUID.randomUUID().toString(), revisedRequest).andExpect(status().isAccepted());
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        assertEquals("different data", runFixtureCommand(repo, "git", "show", "HEAD:review.txt"));
        var commands = gatePayload(gateId).path("worker_commands");
        assertEquals(command, commands.get(0));
        assertEquals("APPLIED", commands.get(1).path("status").asText());
    }

    @Test
    void stopBeforeApprovalApplicationCancelsTheCommandAndKeepsTheReceipt() throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var request = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.get("resource_version"),
                "comment", "Accepted approval"));
        String key = UUID.randomUUID().toString();
        String accepted = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        var pending = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        Path repo = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main");
        String before = runFixtureCommand(repo, "git", "rev-parse", "HEAD");

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(pending));
        var stopping = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertTrue(stopFinalizer.finishStop(stopping));

        assertEquals(before, runFixtureCommand(repo, "git", "rev-parse", "HEAD"));
        assertEquals("CANCELLED", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertEquals("CANCELLED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?",
                String.class, gateId));
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertEquals("CANCELLED", gatePayload(gateId).path("worker_commands").get(0).path("status").asText());
        String replay = submitApproval(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(accepted).path("data"), objectMapper.readTree(replay).path("data"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void stopRecordsWhichRepositoryRestorationWasVerified(boolean restored) throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var request = Map.<String, Object>of("expected_gate_version", gate.get("resource_version"),
                "expected_discussion_version", readApprovalDiscussionVersion(gateId),
                "manual_instruction", "Refine the result", "keep_changes", false, "session_policy", "new_session",
                "selected_message_ids", List.of());
        String key = UUID.randomUUID().toString();
        String accepted = submitRework(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        var pending = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        if (restored) {
            doThrow(new IllegalStateException("Simulated loss before the rework transition"))
                    .when(AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(gateDecisionTransactions))
                    .completeAcceptedGateRework(any(), any(), any(), any(), any(), anyString());
            assertThrows(IllegalStateException.class, () -> steps.processOwnedTickStep(pending));
        }
        Path reviewFile = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main/review.txt");
        assertEquals(!restored, Files.exists(reviewFile));

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(pending));
        assertTrue(stopFinalizer.finishStop(queue.findOwnedRun(worker, runId).orElseThrow().fence()));

        var command = gatePayload(gateId).path("worker_commands").get(0);
        assertEquals("CANCELLED", command.path("status").asText());
        assertEquals(restored ? "RESTORED" : "NOT_STARTED", command.path("repository_outcomes").path("main").asText());
        assertEquals("CANCELLED", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        String replay = submitRework(gateId, key, request).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(accepted).path("data"), objectMapper.readTree(replay).path("data"));
    }

    @Test
    void acceptsReworkWithConfirmedMessagesAndDatabaseCheckpointWhileOwnerIsOffline() throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version, node_execution_id FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var confirmed = saveApprovalComment(gateId, "confirmed remark");
        var excluded = saveApprovalComment(gateId, "excluded remark");
        var source = jdbcTemplate.queryForMap("""
                SELECT id, pre_attempt_sha, checkpoint_ref FROM node_executions WHERE run_id = ? AND node_id = 'prepare'
                """, runId);
        Path root = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot());
        Path unavailable = Files.move(root, root.resolveSibling("offline-" + runId));
        jdbcTemplate.update("UPDATE run_workers SET state = 'UNREACHABLE' WHERE worker_id = ?", worker.workerId());
        String discussionVersion = readApprovalDiscussionVersion(gateId);
        var body = new LinkedHashMap<String, Object>(Map.of("expected_gate_version", gate.get("resource_version"),
                "instruction", "unconfirmed client preview", "manual_instruction", "author instruction",
                "keep_changes", false, "session_policy", "new_session",
                "selected_message_ids", List.of(confirmed.path("id").asText())));
        String key = UUID.randomUUID().toString();
        submitRework(gateId, key, body).andExpect(status().isBadRequest());
        body.put("expected_discussion_version", discussionVersion);
        var accepted = submitRework(gateId, key, body).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        var receipt = objectMapper.readTree(accepted).path("data");
        var command = gatePayload(gateId).path("worker_commands").get(0);
        assertEquals(receipt.path("command_id"), command.path("command_id"));
        assertEquals("on_rework", receipt.path("transition").asText());
        assertEquals("REWORK", command.path("kind").asText());
        assertEquals("prepare", command.path("target_node_id").asText());
        assertEquals(discussionVersion, command.path("expected_discussion_version").asText());
        assertEquals(source.get("id").toString(), command.path("checkpoint").path("executionId").asText());
        assertEquals(source.get("pre_attempt_sha"), command.path("checkpoint").path("preAttemptSha").asText());
        assertEquals(source.get("checkpoint_ref"), command.path("checkpoint").path("checkpointRef").asText());
        assertFalse(command.path("effective_request").path("keepChanges").asBoolean(true));
        assertEquals("new_session", command.path("effective_request").path("sessionPolicy").asText());
        assertTrue(command.path("discussion").path("instruction").asText().contains("author instruction"));
        assertTrue(command.path("discussion").path("instruction").asText().contains("confirmed remark"));
        assertFalse(command.path("discussion").toString().contains("excluded remark"));
        assertFalse(command.path("discussion").toString().contains(excluded.path("id").asText()));
        assertFalse(command.path("discussion").toString().contains("unconfirmed client preview"));
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertEquals("review content", Files.readString(unavailable.resolve("main/review.txt")));

        var replay = submitRework(gateId, key, body).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        assertEquals(receipt, objectMapper.readTree(replay).path("data"));

        jdbcTemplate.update("UPDATE gate_review_comments SET body = ? WHERE id = ?",
                "modified live discussion", UUID.fromString(confirmed.path("id").asText()));
        Files.move(unavailable, root);
        var replacement = replaceOwnedInputWorker(worker);
        var work = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        doThrow(new IllegalStateException("Simulated failure before the rework transition")).doCallRealMethod()
                .when(AopTestUtils.<GateDecisionTxService>getUltimateTargetObject(gateDecisionTransactions))
                .completeAcceptedGateRework(any(), any(), any(), any(), any(), anyString());
        assertThrows(IllegalStateException.class, () -> steps.processOwnedTickStep(work));
        var interrupted = gatePayload(gateId);
        assertEquals(receipt.path("command_id"), interrupted.path("finalization_intent").path("command_id"));
        assertEquals(command.path("checkpoint"), interrupted.path("finalization_intent").path("checkpoint"));
        assertEquals("ACCEPTED", interrupted.path("worker_commands").get(0).path("status").asText());
        assertFalse(Files.exists(root.resolve("main/review.txt")));

        var resumed = replaceOwnedInputWorker(replacement);
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
        var resumedFence = queue.findOwnedRun(resumed, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(resumedFence));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(resumedFence));
        assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertEquals("prepare", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertFalse(Files.exists(root.resolve("main/review.txt")));

        var applied = gatePayload(gateId);
        assertEquals("APPLIED", applied.path("worker_commands").get(0).path("status").asText());
        assertEquals("REWORK_REQUESTED", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_instances WHERE id = ?", String.class, gateId));
        String instruction = applied.path("instruction").asText();
        assertTrue(instruction.contains("confirmed remark"));
        assertFalse(instruction.contains("modified live discussion"));
        assertFalse(instruction.contains("excluded remark"));
        var revisited = auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "revisit_requested")
                .orElseThrow();
        var revisitPayload = objectMapper.readTree(revisited.getPayloadJson());
        assertEquals(instruction, revisitPayload.path("rework_instruction").asText());
        UUID targetAttemptId = (UUID) source.get("id");
        UUID gateAttemptId = (UUID) gate.get("node_execution_id");
        assertEquals(targetAttemptId.toString(), revisitPayload.path("target_execution_id").asText());
        assertEquals(objectMapper.valueToTree(List.of(targetAttemptId.toString(), gateAttemptId.toString())),
                revisitPayload.path("excluded_execution_ids"));
        var historicalTarget = attempts.findByIdAndRunId(targetAttemptId, runId).orElseThrow();
        var historicalGate = attempts.findByIdAndRunId(gateAttemptId, runId).orElseThrow();
        assertFalse(historicalTarget.getCurrentLine());
        assertFalse(historicalGate.getCurrentLine());
        assertEquals(NodeExecutionStatus.SUCCEEDED, historicalTarget.getStatus());
        assertEquals(NodeExecutionStatus.SUCCEEDED, historicalGate.getStatus());
        assertEquals(source.get("pre_attempt_sha"), historicalTarget.getPreAttemptSha());
        assertEquals(source.get("checkpoint_ref"), historicalTarget.getCheckpointRef());
        assertEquals(historicalTarget.getPreAttemptSha(), runFixtureCommand(root.resolve("main"),
                "git", "rev-parse", historicalTarget.getCheckpointRef()));

        for (String phase : List.of("prepare", "review")) {
            var next = queue.findOwnedRun(resumed, runId).orElseThrow().fence();
            assertEquals(phase, next.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(next));
        }
        UUID newGateId = jdbcTemplate.queryForObject("""
                SELECT id FROM gate_instances WHERE run_id = ? AND closed_at IS NULL
                """, UUID.class, runId);
        assertNotEquals(gateId, newGateId);
        String oldTab = objectMapper.writeValueAsString(Map.of("body", "Old tab",
                "client_request_id", UUID.randomUUID().toString()));
        mockMvc.perform(post("/api/runtime/gates/{gateId}/review-comments", gateId)
                        .header("Authorization", "Bearer " + token).contentType("application/json").content(oldTab))
                .andExpect(status().isConflict());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM gate_review_comments WHERE gate_id = ?",
                Integer.class, newGateId));
        assertEquals(newGateId.toString(), saveApprovalComment(newGateId, "New visit").path("gate_id").asText());
        assertEquals(receipt, objectMapper.readTree(submitRework(gateId, key, body).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString()).path("data"));
    }

    @ParameterizedTest
    @CsvSource({"false,false", "true,true", "true,false"})
    void lastUnanimousVoteAcceptsOneReviewOutcomeWhileTheOwnerIsOffline(boolean rework, boolean usePreview) throws Exception {
        flow = createOwnedApprovalFlow();
        String verdict = rework ? "REWORK" : "APPROVE";
        var qa = createTeamUser("owned-review-qa-" + verdict.toLowerCase(java.util.Locale.ROOT) + "-" + usePreview,
                "test", ru.hgd.sdlc.domain.auth.TeamRole.QA,
                ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        String qaToken = loginFresh(qa.getUsername(), "test");
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        var startBody = new LinkedHashMap<String, Object>(Map.of("expected_gate_version", gate.get("resource_version"),
                "initial_verdict", verdict, "comment", "initial review", "client_request_id", UUID.randomUUID().toString()));
        String previewInstruction = "Review request\n\n> initial confirmed context";
        if (rework) {
            saveApprovalComment(gateId, "initial confirmed context");
            startBody.put("rework", Map.of("instruction", usePreview ? previewInstruction : "Review request",
                    "review_comments_included", usePreview,
                    "keep_changes", false, "session_policy", "new_session"));
        }
        String started = mockMvc.perform(post("/api/runtime/gates/{gateId}/start-review", gateId)
                        .header("Authorization", "Bearer " + token).contentType("application/json")
                        .content(objectMapper.writeValueAsString(startBody)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var cycle = objectMapper.readTree(started).path("data").path("cycle");
        UUID cycleId = UUID.fromString(cycle.path("id").asText());
        if (rework) {
            var selection = approvalFileSelection(gateId);
            String signature = confirmApprovalFileSelection(gateId, selection);
            selection.put("body", "remark after the review started");
            selection.put("context_signature", signature);
            selection.put("client_request_id", UUID.randomUUID().toString());
            mockMvc.perform(post("/api/runtime/gates/{gateId}/review-comments", gateId)
                            .header("Authorization", "Bearer " + token).contentType("application/json")
                            .content(objectMapper.writeValueAsString(selection)))
                    .andExpect(status().isOk());
        }
        Path root = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot());
        Path unavailable = Files.move(root, root.resolveSibling("offline-" + runId));
        jdbcTemplate.update("UPDATE run_workers SET state = 'UNREACHABLE' WHERE worker_id = ?", worker.workerId());
        var vote = objectMapper.writeValueAsString(Map.of("expected_cycle_version", cycle.path("version").asLong(),
                "verdict", verdict, "reviewer_role", "QA", "comment", "verified",
                "client_request_id", UUID.randomUUID().toString()));
        Callable<JsonNode> voteRequest = () -> {
            String response = mockMvc.perform(post("/api/runtime/gates/{gateId}/review-decision", gateId)
                            .header("Authorization", "Bearer " + qaToken).contentType("application/json").content(vote))
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            return objectMapper.readTree(response).path("data");
        };
        var accepted = voteRequest.call();
        assertEquals(accepted, voteRequest.call());
        assertEquals(rework ? "on_rework" : "on_approve", accepted.path("transition").asText());
        assertEquals("COMPLETED_UNANIMOUS", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_review_cycles WHERE id = ?", String.class, cycleId));
        assertEquals(rework ? "REWORK_REQUESTED" : "APPROVED", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_review_slots WHERE review_cycle_id = ?", String.class, cycleId));
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        var pending = gatePayload(gateId).path("worker_commands");
        assertEquals(1, pending.size());
        assertEquals("REVIEW_OUTCOME", pending.get(0).path("kind").asText());
        assertEquals(accepted.path("command_id"), pending.get(0).path("command_id"));
        assertEquals("review content", Files.readString(unavailable.resolve("main/review.txt")));

        Files.move(unavailable, root);
        var replacement = replaceOwnedInputWorker(worker);
        var work = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work), () ->
                auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "gate_worker_command_blocked")
                        .map(event -> event.getPayloadJson()).orElse("The queued outcome was not applied"));
        var applied = gatePayload(gateId);
        assertEquals("APPLIED", applied.path("worker_commands").get(0).path("status").asText());
        assertEquals("SYSTEM", applied.path("decision_actor_type").asText());
        assertEquals(cycleId.toString(), applied.path("review_cycle_id").asText());
        assertEquals(rework ? "prepare" : "complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        if (rework) {
            String instruction = applied.path("instruction").asText();
            if (usePreview) {
                assertEquals(previewInstruction, instruction);
            } else {
                assertTrue(instruction.contains("Review request"));
                assertTrue(instruction.contains("initial confirmed context"));
                assertTrue(instruction.contains("remark after the review started"));
            }
            assertFalse(pending.get(0).path("request").path("keepChanges").asBoolean());
            assertTrue(pending.get(0).path("effective_request").path("keepChanges").asBoolean());
            assertEquals("review content", Files.readString(root.resolve("main/review.txt")));
        }
        assertEquals(accepted, voteRequest.call());
        qa.setTeamId(createTeam("revoked-review-" + UUID.randomUUID()).getId());
        userRepository.save(qa);
        mockMvc.perform(post("/api/runtime/gates/{gateId}/review-decision", gateId)
                        .header("Authorization", "Bearer " + qaToken).contentType("application/json").content(vote))
                .andExpect(status().isForbidden());
    }

    @Test
    void concurrentApprovalReworkAndReviewStartAcceptOnlyOneGateDecision() throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        var gate = jdbcTemplate.queryForMap("SELECT id, resource_version FROM gate_instances WHERE run_id = ?", runId);
        UUID gateId = (UUID) gate.get("id");
        Object version = gate.get("resource_version");
        String approval = objectMapper.writeValueAsString(Map.of("expected_gate_version", version, "comment", "Approve"));
        Map<String, Object> rework = Map.of("expected_gate_version", version,
                "expected_discussion_version", readApprovalDiscussionVersion(gateId), "selected_message_ids", List.of(),
                "manual_instruction", "rework", "keep_changes", true, "session_policy", "new_session");
        String start = objectMapper.writeValueAsString(Map.of("expected_gate_version", version,
                "initial_verdict", "APPROVE", "client_request_id", UUID.randomUUID().toString()));
        List<Callable<Integer>> requests = List.of(
                () -> submitApproval(gateId, UUID.randomUUID().toString(), approval).andReturn().getResponse().getStatus(),
                () -> submitRework(gateId, UUID.randomUUID().toString(), rework).andReturn().getResponse().getStatus(),
                () -> mockMvc.perform(post("/api/runtime/gates/{gateId}/start-review", gateId)
                                .header("Authorization", "Bearer " + token).contentType("application/json").content(start))
                        .andReturn().getResponse().getStatus()
        );
        var ready = new CountDownLatch(requests.size());
        var send = new CountDownLatch(1);
        var results = new ArrayList<Integer>();
        try (var executor = Executors.newFixedThreadPool(requests.size())) {
            var pending = requests.stream().map(request -> executor.submit(() -> {
                ready.countDown();
                assertTrue(send.await(10, TimeUnit.SECONDS));
                return request.call();
            })).toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            send.countDown();
            for (var response : pending) {
                results.add(response.get(10, TimeUnit.SECONDS));
            }
        }

        assertEquals(2, results.stream().filter(code -> code == 409).count(), results.toString());
        var run = runRepository.findById(runId).orElseThrow();
        if (results.getLast() == 200) {
            assertEquals("WAITING_GATE", run.getStatus().name());
            assertEquals(1, count("gate_review_cycles"));
            assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
            assertTrue(gatePayload(gateId).path("worker_commands").isMissingNode());
        } else {
            assertEquals(1, results.stream().filter(code -> code == 202).count(), results.toString());
            assertEquals("QUEUED", run.getStatus().name());
            assertEquals(0, count("gate_review_cycles"));
            assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
            assertEquals(1, gatePayload(gateId).path("worker_commands").size());
        }
    }

    @Test
    void savedCommentSelectionCanBeSubmittedWhileItsOwnerIsOffline() throws Exception {
        flow = createOwnedApprovalFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "review")) {
            var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, work.nodeId());
            assertEquals("review".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(work));
        }
        UUID gateId = jdbcTemplate.queryForObject("SELECT id FROM gate_instances WHERE run_id = ?", UUID.class, runId);
        var selection = approvalFileSelection(gateId);
        String signature = confirmApprovalFileSelection(gateId, selection);
        assertTrue(signature.matches("[0-9a-f]{64}"));

        Path root = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot());
        Files.writeString(root.resolve("main/review.txt"), "changed after selection");
        Files.move(root, root.resolveSibling("offline-" + runId));
        jdbcTemplate.update("UPDATE run_workers SET state = 'UNREACHABLE' WHERE worker_id = ?", worker.workerId());
        var comment = new LinkedHashMap<>(selection);
        comment.put("body", "A historical comment");
        comment.put("context_signature", signature);
        comment.put("client_request_id", UUID.randomUUID().toString());
        String request = objectMapper.writeValueAsString(comment);

        var altered = new LinkedHashMap<>(comment);
        altered.put("selected_text", "invented selection");
        mockMvc.perform(post("/api/runtime/gates/{gateId}/review-comments", gateId)
                        .header("Authorization", "Bearer " + token).contentType("application/json")
                        .content(objectMapper.writeValueAsString(altered)))
                .andExpect(status().isConflict());

        String path = "/api/runtime/gates/{gateId}/review-comments";
        String created = mockMvc.perform(post(path, gateId).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.selected_text").value("review"))
                .andReturn().getResponse().getContentAsString();
        assertEquals(1, count("gate_review_comments"));
        String replayed = mockMvc.perform(post(path, gateId).header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(request))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(objectMapper.readTree(created).path("data"), objectMapper.readTree(replayed).path("data"));
    }

    private LinkedHashMap<String, Object> approvalFileSelection(UUID gateId) throws Exception {
        String diff = mockMvc.perform(get("/api/gates/{gateId}/diff", gateId).queryParam("path", "main/review.txt")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var source = objectMapper.readTree(diff).path("data");
        return new LinkedHashMap<>(Map.of(
                "repository_alias", "main", "file_path", "review.txt", "diff_side", "HEAD",
                "base_sha", source.path("base_sha").asText(), "head_sha", source.path("head_sha").asText(),
                "range", Map.of("start_line", 1, "start_column", 1, "end_line", 1, "end_column", 7),
                "selected_text", "review"));
    }

    private String confirmApprovalFileSelection(UUID gateId, Map<String, Object> selection) throws Exception {
        String confirmed = mockMvc.perform(post("/api/runtime/gates/{gateId}/review-comments/context", gateId)
                        .header("Authorization", "Bearer " + token).contentType("application/json")
                        .content(objectMapper.writeValueAsString(selection)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(confirmed).path("data").path("context_signature").asText();
    }

    private String readApprovalDiscussionVersion(UUID gateId) throws Exception {
        var discussionReply = mockMvc.perform(get("/api/runtime/gates/{gateId}/review-comments", gateId)
                        .header("X-Include-Discussion-Version", "true").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(discussionReply).path("data").path("discussion_version").asText();
    }

    private JsonNode saveApprovalComment(UUID gateId, String message) throws Exception {
        var request = objectMapper.writeValueAsString(Map.of("body", message, "client_request_id", UUID.randomUUID().toString()));
        var response = mockMvc.perform(post("/api/runtime/gates/{gateId}/review-comments", gateId)
                        .header("Authorization", "Bearer " + token).contentType("application/json").content(request))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("data");
    }

    private ResultActions submitRework(UUID gateId, String requestKey, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/gates/{gateId}/request-rework", gateId)
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", requestKey)
                .contentType("application/json").content(objectMapper.writeValueAsString(body)));
    }

    private ResultActions submitApproval(UUID gateId, String requestKey, String body) throws Exception {
        return mockMvc.perform(post("/api/gates/{gateId}/approve", gateId)
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", requestKey)
                .contentType("application/json").content(body));
    }

    private String createOwnedApprovalFlow() throws Exception {
        return createOwnedApprovalFlow("printf 'review content' > review.txt");
    }

    private String createOwnedApprovalFlow(String instruction) throws Exception {
        return createPublishedFlow("owned-approval", """
                id: owned-approval
                version: "1.0"
                canonical_name: owned-approval@1.0
                title: Owned approval
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare review
                    type: command
                    instruction: %s
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: review}
                  - id: review
                    title: Review
                    type: human_approval
                    assignee: TEAM_MEMBER
                    reviewers: [QA]
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve: {transition: complete}
                    on_rework: {transition: prepare}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(instruction), "prepare").getCanonicalName();
    }

    @ParameterizedTest
    @EnumSource(InputGateScenario.class)
    void ownedInputGateFreezesItsWorkspacePathAndPreviousFileHash(InputGateScenario scenario) throws Exception {
        boolean skip = scenario == InputGateScenario.SKIPPED;
        boolean projectFile = scenario == InputGateScenario.PROJECT_FILE || scenario == InputGateScenario.REWORK;
        flow = createPublishedFlow("owned-input-snapshot", """
                id: owned-input-snapshot
                version: "1.0"
                canonical_name: owned-input-snapshot@1.0
                title: Owned input snapshot
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare answer
                    type: command
                    instruction: %s
                    execution_context: []
                    produced_artifacts:
                      - {scope: run, path: answer.txt, required: true}
                    expected_mutations: []
                    on_success: {transition: input}
                  - id: input
                    title: Answer
                    type: human_input
                    instruction: Fill the answer.
                    allowed_roles: [DEV]
                    execution_context:
                      - {type: artifact_ref, node_id: prepare, path: answer.txt, scope: run,
                         required: true, modifiable: true, transfer_mode: by_ref}
                    produced_artifacts:
                      - {scope: run, path: answer.txt, required: true}
                    expected_mutations: []
                    on_submit: {transition: complete}
                    on_rework: {transition: prepare}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted("printf 'draft answer' > .hgsdlc/nodes/prepare/attempt-1/answer.txt"
                        + (projectFile ? "; printf 'checkout answer' > main/answer.txt" : "")),
                "prepare").getCanonicalName();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var request = skip ? Map.<String, Object>of("gate_mode", "skip_all_gates") : Map.<String, Object>of();
        UUID runId = UUID.fromString(createdData(submit(request)).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var ready = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(ready));
        var input = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals("input", input.nodeId());

        assertEquals(skip ? Outcome.ADVANCED : Outcome.PAUSED, steps.processOwnedTickStep(input));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(input));
        var waiting = runRepository.findById(runId).orElseThrow();
        if (skip) {
            assertEquals("QUEUED", waiting.getStatus().name());
            assertEquals("complete", waiting.getCurrentNodeId());
            assertEquals(0, count("gate_instances"));
            assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("""
                    SELECT status FROM node_executions WHERE run_id = ? AND node_id = 'input'
                    """, String.class, runId));
            return;
        }
        assertEquals("WAITING_GATE", waiting.getStatus().name());
        String payload = jdbcTemplate.queryForObject("""
                SELECT payload_json FROM gate_instances WHERE run_id = ? AND gate_kind = 'HUMAN_INPUT'
                """, String.class, runId);
        JsonNode artifact = objectMapper.readTree(payload).path("human_input_artifacts").get(0);
        Path workspaceRoot = Path.of(waiting.getWorkspaceRoot());
        Path source = workspaceRoot.resolve(".hgsdlc/nodes/prepare/attempt-1/answer.txt");
        Path checkout = workspaceRoot.resolve("main/answer.txt");
        var path = workspaceRoot.resolve(artifact.path("workspace_path").asText()).normalize();
        assertEquals(workspaceRoot.resolve(".hgsdlc/nodes/input/attempt-1/answer.txt"), path);
        assertTrue(artifact.path("target_scope").isMissingNode());
        assertTrue(artifact.path("repository_alias").isMissingNode());
        assertEquals("draft answer", Files.readString(source));
        if (projectFile) {
            assertEquals("checkout answer", Files.readString(checkout));
        }
        byte[] frozenBytes = Files.readAllBytes(path);
        String expectedSha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(frozenBytes));
        var displayedContent = artifact.path("content").asText();
        assertEquals("draft answer", displayedContent);
        assertEquals(new String(frozenBytes, StandardCharsets.UTF_8), displayedContent);
        assertEquals(expectedSha, artifact.path("expected_previous_sha").asText());
        assertEquals("WAITING_GATE", jdbcTemplate.queryForObject("""
                SELECT status FROM node_executions WHERE run_id = ? AND node_id = 'input'
                """, String.class, runId));

        var gate = jdbcTemplate.queryForMap("""
                SELECT id, resource_version FROM gate_instances WHERE run_id = ? AND gate_kind = 'HUMAN_INPUT'
                """, runId);
        var gateId = (UUID) gate.get("id");
        var submission = objectMapper.createObjectNode()
                .put("expected_gate_version", ((Number) gate.get("resource_version")).longValue());
        String answer = "confirmed answer";
        submission.putArray("artifacts").addObject()
                .put("artifact_key", artifact.path("artifact_key").asText())
                .put("path", artifact.path("path").asText())
                .put("scope", "run")
                .put("content_base64", Base64.getEncoder().encodeToString(answer.getBytes(StandardCharsets.UTF_8)));
        jdbcTemplate.update("UPDATE run_workers SET state = 'UNREACHABLE' WHERE worker_id = ?", worker.workerId());
        assertTrue(queue.findOwnedRun(worker, runId).isEmpty());
        var developer = createTeamUser("input-dev-" + UUID.randomUUID(), "test", TeamRole.DEV,
                ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        String developerToken = loginFresh(developer.getUsername(), "test");
        if (scenario == InputGateScenario.REWORK) {
            Path root = Path.of(waiting.getWorkspaceRoot());
            Path offline = Files.move(root, root.resolveSibling("offline-" + runId));
            String key = UUID.randomUUID().toString();
            var body = Map.<String, Object>of("expected_gate_version", gate.get("resource_version"),
                    "instruction", "Revise the draft", "keep_changes", true, "session_policy", "new_session");
            Callable<ResultActions> requestRework = () -> mockMvc.perform(post("/api/gates/{gateId}/request-rework", gateId)
                    .header("Authorization", "Bearer " + developerToken).header("Idempotency-Key", key)
                    .contentType("application/json").content(objectMapper.writeValueAsString(body)));
            String response = requestRework.call().andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.data.transition").value("on_rework"))
                    .andReturn().getResponse().getContentAsString();
            assertFalse(Files.exists(root));
            assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?",
                    UUID.class, runId));
            Files.move(offline, root);
            var replacement = replaceOwnedInputWorker(worker);
            assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(replacement, runId).orElseThrow().fence()));
            assertEquals("prepare", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
            assertEquals("REWORK_REQUESTED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?",
                    String.class, gateId));
            assertEquals("APPLIED", gatePayload(gateId).path("worker_commands").get(0).path("status").asText());
            assertArrayEquals(frozenBytes, Files.readAllBytes(path));
            assertArrayEquals(frozenBytes, Files.readAllBytes(source));
            assertEquals("checkout answer", Files.readString(checkout));
            String replay = requestRework.call().andExpect(status().isAccepted())
                    .andReturn().getResponse().getContentAsString();
            assertEquals(objectMapper.readTree(response).path("data"), objectMapper.readTree(replay).path("data"));
            developer.setTeamRole(TeamRole.QA);
            userRepository.save(developer);
            requestRework.call().andExpect(status().isForbidden());
            return;
        }
        var qa = createTeamUser("input-qa-" + UUID.randomUUID(), "test", TeamRole.QA,
                ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID);
        mockMvc.perform(post("/api/gates/{gateId}/submit-input", gateId)
                        .header("Authorization", "Bearer " + loginFresh(qa.getUsername(), "test"))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType("application/json").content(submission.toString()))
                .andExpect(status().isForbidden());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM run_input_files WHERE gate_id = ?",
                Integer.class, gateId));
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));

        String key = UUID.randomUUID().toString();
        Callable<org.springframework.test.web.servlet.MvcResult> submitInput = () ->
                mockMvc.perform(post("/api/gates/{gateId}/submit-input", gateId)
                        .header("Authorization", "Bearer " + developerToken).header("Idempotency-Key", key)
                        .contentType("application/json").content(submission.toString())).andReturn();
        org.springframework.test.web.servlet.MvcResult first;
        org.springframework.test.web.servlet.MvcResult concurrent;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(submitInput);
            var b = executor.submit(submitInput);
            first = a.get(10, TimeUnit.SECONDS);
            concurrent = b.get(10, TimeUnit.SECONDS);
        }
        assertEquals(202, first.getResponse().getStatus());
        assertEquals(202, concurrent.getResponse().getStatus());
        JsonNode receipt = objectMapper.readTree(first.getResponse().getContentAsString()).path("data");
        JsonNode replay = objectMapper.readTree(concurrent.getResponse().getContentAsString()).path("data");
        assertEquals(receipt, replay);
        var commandId = UUID.fromString(receipt.path("command_id").asText());
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertEquals("AWAITING_INPUT", jdbcTemplate.queryForObject(
                "SELECT status FROM gate_instances WHERE id = ?", String.class, gateId));
        assertArrayEquals(frozenBytes, Files.readAllBytes(path));
        assertEquals(answer, jdbcTemplate.queryForObject("""
                SELECT convert_from(content, 'UTF8') FROM run_input_files WHERE source_id = ? AND gate_id = ?
                """, String.class, commandId, gateId));
        String accepted = jdbcTemplate.queryForObject("SELECT payload_json FROM gate_instances WHERE id = ?",
                String.class, gateId);
        var commands = objectMapper.readTree(accepted).path("worker_commands");
        assertEquals(1, commands.size());
        assertEquals(commandId.toString(), commands.get(0).path("command_id").asText());
        var acceptedFile = commands.get(0).path("files").get(0);
        assertEquals(expectedSha, acceptedFile.path("expected_previous_sha").asText());
        assertTrue(acceptedFile.path("target_scope").isMissingNode());
        assertTrue(acceptedFile.path("repository_alias").isMissingNode());
        submission.put("comment", "modified body");
        assertEquals(409, submitInput.call().getResponse().getStatus());
        submission.remove("comment");

        var replacement = replaceOwnedInputWorker(worker);
        var pending = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(pending));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(pending));
        assertEquals(answer, Files.readString(path));
        assertArrayEquals(frozenBytes, Files.readAllBytes(source));
        if (projectFile) {
            assertEquals("checkout answer", Files.readString(checkout));
        }
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        var applied = jdbcTemplate.queryForMap("SELECT status, payload_json FROM gate_instances WHERE id = ?", gateId);
        assertEquals("SUBMITTED", applied.get("status"));
        var history = objectMapper.readTree((String) applied.get("payload_json")).path("worker_commands");
        assertEquals(commandId.toString(), history.get(0).path("command_id").asText());
        assertEquals("APPLIED", history.get(0).path("status").asText());
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("""
                SELECT status FROM node_executions WHERE run_id = ? AND node_id = 'input'
                """, String.class, runId));
        var finalReplay = submitInput.call().getResponse();
        assertEquals(202, finalReplay.getStatus());
        assertEquals(receipt, objectMapper.readTree(finalReplay.getContentAsString()).path("data"));

        developer.setTeamRole(TeamRole.QA);
        userRepository.save(developer);
        assertEquals(403, submitInput.call().getResponse().getStatus());
    }

    private enum InputGateScenario {
        RUN_SCOPE, PROJECT_FILE, SKIPPED, REWORK
    }

    @ParameterizedTest
    @EnumSource(InputInterruption.class)
    void ownedInputPreservesItsCommandAndKnownFilesAcrossFailure(InputInterruption interruption) throws Exception {
        switch (interruption) {
            case COMPACT_RETRY, COMPACT_STOP, COMPACT_CONFLICT, RESET_PARTIAL_RETRY, RESET_COMPLETE_RETRY,
                    RESET_STOP, INVALID_RESET_RETRY -> {
                verifyCompactInputAcrossFailure(interruption);
                return;
            }
            default -> { }
        }
        boolean rollback = interruption == InputInterruption.ACCEPT_ROLLBACK;
        var fixture = prepareTwoOwnedInputFiles(rollback);
        var runId = fixture.runId();
        var gateId = fixture.gateId();
        var work = queue.findOwnedRun(fixture.worker(), runId).orElseThrow().fence();
        if (rollback) {
            assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work));
            assertEquals("received one", Files.readString(fixture.first()));
            assertEquals("received two", Files.readString(fixture.second()));
            return;
        }
        boolean stop = interruption == InputInterruption.STOP || interruption == InputInterruption.RESTART_DURING_STOP;
        if (interruption == InputInterruption.UNSUPPORTED_SCHEMA) {
            var payload = gatePayload(gateId);
            ((com.fasterxml.jackson.databind.node.ObjectNode) payload.path("worker_commands").get(0))
                    .put("schema_version", 99);
            jdbcTemplate.update("UPDATE gate_instances SET payload_json = ? WHERE id = ?", payload.toString(), gateId);
            assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
            assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
            assertEquals("draft one", Files.readString(fixture.first()));
            assertEquals("draft two", Files.readString(fixture.second()));
            assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?",
                    UUID.class, runId));
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'gate_worker_command_blocked'
                        AND payload_json LIKE '%UNSUPPORTED_SCHEMA_VERSION%'
                    """, Integer.class, runId));
            return;
        }

        var interruptFirstReplacement = new AtomicBoolean(true);
        doAnswer(call -> {
            var prepared = (WorkspacePort.PreparedAtomicWrite) call.callRealMethod();
            return new WorkspacePort.PreparedAtomicWrite() {
                @Override
                public void replace() throws java.io.IOException {
                    prepared.replace();
                    if (!interruptFirstReplacement.getAndSet(false)) {
                        return;
                    }
                    if (stop) {
                        try {
                            mockMvc.perform(post("/api/runs/{runId}/cancel", runId)
                                            .header("Authorization", "Bearer " + token))
                                    .andExpect(status().isAccepted());
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                    } else {
                        throw new java.io.IOException("Simulated interruption after the first atomic replacement");
                    }
                }

                @Override
                public void close() throws java.io.IOException {
                    prepared.close();
                }
            };
        }).when(workspace).prepareAtomicWrite(eq(fixture.first()), any(byte[].class));

        if (stop) {
            assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
            assertEquals("STOPPING", runRepository.findById(runId).orElseThrow().getStatus().name());
            if (interruption == InputInterruption.RESTART_DURING_STOP) {
                var replacement = startOwnedInputWorker(fixture.worker());
                assertTrue(startupRecovery.reconcileBeforeReady(replacement));
                assertTrue(registry.markReady(replacement, settingsRevision()));
            } else {
                var stopping = queue.findOwnedRun(fixture.worker(), runId).orElseThrow().fence();
                var processControl = mock(AcpProcessLifecyclePort.class);
                new OwnedRunStopHandler(Runnable::run, (fence, timeout) -> true, processControl, stopFinalizer,
                        Duration.ofSeconds(1)).accept(stopping);
            }
            assertEquals("CANCELLED", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals("received one", Files.readString(fixture.first()));
            assertEquals("draft two", Files.readString(fixture.second()));
            assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
            var finalCommand = gatePayload(gateId).path("worker_commands").get(0);
            assertEquals("CANCELLED", finalCommand.path("status").asText());
            var outcomes = finalCommand.path("file_outcomes");
            assertEquals(2, outcomes.size());
            assertEquals("APPLIED", outcomes.get(0).path("status").asText());
            assertEquals("PENDING", outcomes.get(1).path("status").asText());
            return;
        }

        assertThrows(java.io.UncheckedIOException.class, () -> steps.processOwnedTickStep(work));
        assertEquals("received one", Files.readString(fixture.first()));
        assertEquals("draft two", Files.readString(fixture.second()));
        assertEquals("ACCEPTED", gatePayload(gateId).path("worker_commands").get(0).path("status").asText());
        assertEquals(gateId, jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?",
                UUID.class, runId));

        boolean conflict = interruption == InputInterruption.CONFLICT;
        if (conflict) {
            Files.writeString(fixture.second(), "unrelated edit");
        }
        var replacement = replaceOwnedInputWorker(fixture.worker());
        var resumed = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        assertEquals(conflict ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(resumed));
        verify(workspace, times(conflict ? 2 : 1)).prepareAtomicWrite(eq(fixture.first()), any(byte[].class));
        assertEquals(conflict ? "draft one" : "received one", Files.readString(fixture.first()));
        assertEquals(conflict ? "draft two" : "received two", Files.readString(fixture.second()));
        assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
        var payload = gatePayload(gateId);
        assertEquals(conflict ? "CONFLICT" : "APPLIED", payload.path("worker_commands").get(0).path("status").asText());
        assertEquals(conflict ? "WAITING_GATE" : "QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
        if (conflict) {
            assertEquals("draft one", payload.path("human_input_artifacts").get(0).path("content").asText());
            assertEquals("draft two", payload.path("human_input_artifacts").get(1).path("content").asText());
            assertEquals(ChecksumUtil.sha256("draft one"), payload.path("human_input_artifacts").get(0)
                    .path("expected_previous_sha").asText());
            assertEquals(ChecksumUtil.sha256("draft two"), payload.path("human_input_artifacts").get(1)
                    .path("expected_previous_sha").asText());
            assertEquals("CONFLICT", payload.path("worker_commands").get(0).path("file_outcomes")
                    .get(1).path("status").asText());
            long latestGateVersion = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id = ?",
                    Long.class, gateId);
            submitTwoInputFiles(gateId, latestGateVersion, UUID.randomUUID().toString(), "revised")
                    .andExpect(status().isAccepted());
            var commands = gatePayload(gateId).path("worker_commands");
            assertEquals(2, commands.size());
            assertEquals("CONFLICT", commands.get(0).path("status").asText());
            assertEquals("ACCEPTED", commands.get(1).path("status").asText());
            assertEquals("draft two", Files.readString(fixture.second()));
            var revised = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
            assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(revised));
            assertEquals("revised one", Files.readString(fixture.first()));
            assertEquals("revised two", Files.readString(fixture.second()));
        }
    }

    private void verifyCompactInputAcrossFailure(InputInterruption interruption) throws Exception {
        boolean invalid = interruption == InputInterruption.INVALID_RESET_RETRY;
        var fixture = prepareTwoOwnedInputFiles(false, true, invalid);
        var runId = fixture.runId();
        var gateId = fixture.gateId();
        var owner = fixture.worker();
        var work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
        String firstDraft = twoInputContent("one", "draft", true);
        String secondDraft = twoInputContent("two", "draft", true);
        String secondReceived = twoInputContent("two", "received", true);

        if (!invalid) {
            boolean stop = interruption == InputInterruption.COMPACT_STOP;
            interruptAfterInputWrite(fixture.first(), bytes -> new String(bytes, StandardCharsets.UTF_8)
                    .stripLeading().startsWith("["), runId, stop);
            if (stop) {
                assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
                assertCompactAnswer(fixture.first(), "one", "received");
                assertEquals(secondReceived, Files.readString(fixture.second()));
                assertStoppedInputFiles(fixture, owner, "APPLIED", "APPLIED");
                assertInputSources(fixture, firstDraft, secondDraft);
                return;
            }
            var interruptedWork = work;
            assertThrows(java.io.UncheckedIOException.class, () -> steps.processOwnedTickStep(interruptedWork));
            assertCompactAnswer(fixture.first(), "one", "received");
            assertEquals(secondReceived, Files.readString(fixture.second()));
            assertPendingInput(fixture);
            owner = replaceOwnedInputWorker(owner);
            work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
            if (interruption == InputInterruption.COMPACT_RETRY) {
                assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work));
                assertAppliedCompactInput(fixture, "received");
                assertInputSources(fixture, firstDraft, secondDraft);
                return;
            }
            Files.writeString(fixture.second(), "unrelated edit");
        }

        if (interruption != InputInterruption.COMPACT_CONFLICT) {
            boolean fullReset = interruption == InputInterruption.RESET_COMPLETE_RETRY;
            boolean stop = interruption == InputInterruption.RESET_STOP;
            Path resetFile = fullReset ? fixture.second() : fixture.first();
            byte[] expectedDraft = (fullReset ? secondDraft : firstDraft).getBytes(StandardCharsets.UTF_8);
            interruptAfterInputWrite(resetFile, bytes -> java.util.Arrays.equals(bytes, expectedDraft), runId, stop);
            if (stop) {
                assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
                assertEquals(firstDraft, Files.readString(fixture.first()));
                assertEquals("unrelated edit", Files.readString(fixture.second()));
                assertStoppedInputFiles(fixture, owner, "PENDING", "CONFLICT");
                assertInputSources(fixture, firstDraft, secondDraft);
                return;
            }
            var interruptedWork = work;
            assertThrows(java.io.UncheckedIOException.class, () -> steps.processOwnedTickStep(interruptedWork));
            assertPendingInput(fixture);
            assertEquals(firstDraft, Files.readString(fixture.first()));
            assertEquals(fullReset || invalid ? secondDraft : "unrelated edit", Files.readString(fixture.second()));
            owner = replaceOwnedInputWorker(owner);
            work = queue.findOwnedRun(owner, runId).orElseThrow().fence();
            if (fullReset) {
                assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(work));
                assertAppliedCompactInput(fixture, "received");
                assertInputSources(fixture, firstDraft, secondDraft);
                return;
            }
        }

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(work));
        assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        assertTrue(gateInputFiles.pendingGateId(runId).isEmpty());
        assertEquals(firstDraft, Files.readString(fixture.first()));
        assertEquals(secondDraft, Files.readString(fixture.second()));
        var payload = gatePayload(gateId);
        var history = payload.path("worker_commands");
        assertEquals(1, history.size());
        assertEquals(invalid ? "INVALID" : "CONFLICT", history.get(0).path("status").asText());
        if (!invalid) {
            assertEquals("CONFLICT", history.get(0).path("file_outcomes").get(1).path("status").asText());
        }
        var artifacts = payload.path("human_input_artifacts");
        assertEquals(firstDraft, artifacts.get(0).path("content").asText());
        assertEquals(secondDraft, artifacts.get(1).path("content").asText());
        assertEquals(ChecksumUtil.sha256(firstDraft), artifacts.get(0).path("expected_previous_sha").asText());
        assertEquals(ChecksumUtil.sha256(secondDraft), artifacts.get(1).path("expected_previous_sha").asText());
        assertEquals(0, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'gate_input_submitted'
                """, Integer.class, runId));
        assertInputSources(fixture, firstDraft, secondDraft);

        long gateVersion = jdbcTemplate.queryForObject("SELECT resource_version FROM gate_instances WHERE id = ?",
                Long.class, gateId);
        submitTwoInputFiles(gateId, gateVersion, UUID.randomUUID().toString(), "revised", true, false)
                .andExpect(status().isAccepted());
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        assertCompactAnswer(fixture.first(), "one", "revised");
        assertCompactAnswer(fixture.second(), "two", "revised");
        assertEquals(2, gatePayload(gateId).path("worker_commands").size());
        assertEquals("APPLIED", gatePayload(gateId).path("worker_commands").get(1).path("status").asText());
        assertInputSources(fixture, firstDraft, secondDraft);
    }

    private void interruptAfterInputWrite(Path path, java.util.function.Predicate<byte[]> match,
            UUID runId, boolean stop) throws Exception {
        var interrupt = new AtomicBoolean(true);
        doAnswer(call -> {
            byte[] content = call.getArgument(1);
            boolean matches = match.test(content);
            var prepared = (WorkspacePort.PreparedAtomicWrite) call.callRealMethod();
            return new WorkspacePort.PreparedAtomicWrite() {
                @Override
                public void replace() throws java.io.IOException {
                    prepared.replace();
                    if (!matches || !interrupt.getAndSet(false)) {
                        return;
                    }
                    if (stop) {
                        try {
                            mockMvc.perform(post("/api/runs/{runId}/cancel", runId)
                                            .header("Authorization", "Bearer " + token))
                                    .andExpect(status().isAccepted());
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                    } else {
                        throw new java.io.IOException("Simulated interruption after writing an input file");
                    }
                }

                @Override
                public void close() throws java.io.IOException {
                    prepared.close();
                }
            };
        }).when(workspace).prepareAtomicWrite(eq(path), any(byte[].class));
    }

    private void assertPendingInput(TwoInputFiles fixture) throws Exception {
        assertEquals(RunStatus.QUEUED, runRepository.findById(fixture.runId()).orElseThrow().getStatus());
        assertEquals(fixture.gateId(), gateInputFiles.pendingGateId(fixture.runId()).orElseThrow());
        var history = gatePayload(fixture.gateId()).path("worker_commands");
        assertEquals(1, history.size());
        assertEquals("ACCEPTED", history.get(0).path("status").asText());
    }

    private void assertStoppedInputFiles(TwoInputFiles fixture, Identity owner, String firstStatus,
            String secondStatus) throws Exception {
        UUID runId = fixture.runId();
        assertEquals(RunStatus.STOPPING, runRepository.findById(runId).orElseThrow().getStatus());
        var stopping = queue.findOwnedRun(owner, runId).orElseThrow().fence();
        new OwnedRunStopHandler(Runnable::run, (fence, timeout) -> true, mock(AcpProcessLifecyclePort.class),
                stopFinalizer, Duration.ofSeconds(1)).accept(stopping);
        assertEquals(RunStatus.CANCELLED, runRepository.findById(runId).orElseThrow().getStatus());
        assertTrue(gateInputFiles.pendingGateId(runId).isEmpty());
        var history = gatePayload(fixture.gateId()).path("worker_commands");
        assertEquals(1, history.size());
        var command = history.get(0);
        assertEquals("CANCELLED", command.path("status").asText());
        var outcomes = command.path("file_outcomes");
        assertEquals(2, outcomes.size());
        assertEquals(firstStatus, outcomes.get(0).path("status").asText());
        assertEquals(secondStatus, outcomes.get(1).path("status").asText());
        assertEquals(ChecksumUtil.sha256(Files.readAllBytes(fixture.first())), outcomes.get(0).path("sha256").asText());
        assertEquals(ChecksumUtil.sha256(Files.readAllBytes(fixture.second())), outcomes.get(1).path("sha256").asText());
    }

    private void assertAppliedCompactInput(TwoInputFiles fixture, String answerPrefix) throws Exception {
        UUID runId = fixture.runId();
        assertTrue(gateInputFiles.pendingGateId(runId).isEmpty());
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals("SUBMITTED", jdbcTemplate.queryForObject("SELECT status FROM gate_instances WHERE id = ?",
                String.class, fixture.gateId()));
        var history = gatePayload(fixture.gateId()).path("worker_commands");
        assertEquals(1, history.size());
        assertEquals("APPLIED", history.get(0).path("status").asText());
        assertCompactAnswer(fixture.first(), "one", answerPrefix);
        assertCompactAnswer(fixture.second(), "two", answerPrefix);
        for (Path path : List.of(fixture.first(), fixture.second())) {
            var version = jdbcTemplate.queryForMap("""
                    SELECT checksum, size_bytes FROM artifact_versions WHERE run_id = ? AND path = ? AND kind = 'HUMAN_INPUT'
                    """, runId, path.toString());
            assertEquals(ChecksumUtil.sha256(Files.readAllBytes(path)), version.get("checksum"));
            assertEquals(Files.size(path), ((Number) version.get("size_bytes")).longValue());
        }
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'gate_input_submitted'
                """, Integer.class, runId));
    }

    private void assertCompactAnswer(Path path, String name, String prefix) throws Exception {
        JsonNode expected = objectMapper.readTree("""
                [{"question":"Question %s","answer":"%s %s"}]
                """.formatted(name, prefix, name));
        assertEquals(expected, objectMapper.readTree(Files.readString(path)));
    }

    private void assertInputSources(TwoInputFiles fixture, String firstDraft, String secondDraft) throws Exception {
        Path source = Path.of(runRepository.findById(fixture.runId()).orElseThrow().getWorkspaceRoot())
                .resolve(".hgsdlc/nodes/prepare/attempt-1");
        assertEquals(firstDraft, Files.readString(source.resolve(fixture.first().getFileName())));
        assertEquals(secondDraft, Files.readString(source.resolve(fixture.second().getFileName())));
    }

    @Test
    void ownedInputDoesNotRepeatCommittedEffectsAfterLostResponse() throws Exception {
        var fixture = prepareTwoOwnedInputFiles(false);
        var runId = fixture.runId();
        var gateId = fixture.gateId();
        var work = queue.findOwnedRun(fixture.worker(), runId).orElseThrow().fence();
        var disconnected = new IllegalStateException("Lost Human Input completion response");
        OwnedGateInputRepository target = AopTestUtils.getUltimateTargetObject(gateInputFiles);
        doAnswer(call -> {
            boolean cleared = (boolean) call.callRealMethod();
            assertTrue(cleared);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    throw disconnected;
                }
            });
            return cleared;
        }).when(target).clearPendingGate(runId, gateId);

        assertSame(disconnected, assertThrows(IllegalStateException.class,
                () -> steps.processOwnedTickStep(work)));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(work));
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals("APPLIED", gatePayload(gateId).path("worker_commands").get(0).path("status").asText());
        assertTrue(gateInputFiles.pendingGateId(runId).isEmpty());
        assertEquals("received one", Files.readString(fixture.first()));
        assertEquals("received two", Files.readString(fixture.second()));
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM artifact_versions WHERE run_id = ? AND kind = 'HUMAN_INPUT'
                """, Integer.class, runId));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'gate_input_submitted'
                """, Integer.class, runId));
    }

    @Test
    void ownedInputReplaysBothHistoricalWrapperOrdersAndRejectsChangedContent() throws Exception {
        var fixture = prepareTwoOwnedInputFiles(false);
        UUID gateId = fixture.gateId();
        var originalReceipt = jdbcTemplate.queryForMap("""
                SELECT idempotency_key, request_hash, response_json FROM idempotency_keys
                WHERE scope LIKE ? AND response_status = 202
                """, "human_input:" + gateId + ":%");
        String key = (String) originalReceipt.get("idempotency_key");
        var gateCommand = gatePayload(gateId).path("worker_commands").get(0);
        long version = gateCommand.path("expected_gate_version").asLong();
        var artifacts = List.of("one", "two").stream()
                .map(name -> new SubmittedArtifact(name, name + ".txt", "run",
                        Base64.getEncoder().encodeToString(("received " + name).getBytes(StandardCharsets.UTF_8))))
                .toList();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("gate_id", gateId);
        payload.put("submission", new SubmitInputCommand(version, artifacts, null));
        String canonical = ChecksumUtil.sha256(objectMapper.writeValueAsString(payload));
        String reversed = ChecksumUtil.sha256(objectMapper.writeValueAsString(payload.reversed()));
        assertNotEquals(canonical, reversed);
        assertEquals(canonical, originalReceipt.get("request_hash"));

        var expectedBody = objectMapper.readTree(originalReceipt.get("response_json").toString());
        String canonicalReplay = submitTwoInputFiles(gateId, version, key, "received")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        assertEquals(expectedBody, objectMapper.readTree(canonicalReplay).path("data"));

        assertEquals(1, jdbcTemplate.update("UPDATE idempotency_keys SET request_hash = ? WHERE idempotency_key = ?",
                reversed, key));
        String legacyReplay = submitTwoInputFiles(gateId, version, key, "received")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        assertEquals(expectedBody, objectMapper.readTree(legacyReplay).path("data"));
        submitTwoInputFiles(gateId, version, key, "changed")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.message").value("Idempotency key reused with different request"));
        assertEquals(reversed, jdbcTemplate.queryForObject(
                "SELECT request_hash FROM idempotency_keys WHERE idempotency_key = ?", String.class, key));
        assertEquals(1, gatePayload(gateId).path("worker_commands").size());
    }

    private TwoInputFiles prepareTwoOwnedInputFiles(boolean failFirstAcceptance) throws Exception {
        return prepareTwoOwnedInputFiles(failFirstAcceptance, false, false);
    }

    private TwoInputFiles prepareTwoOwnedInputFiles(boolean failFirstAcceptance, boolean json,
            boolean unchangedSecond) throws Exception {
        String suffix = json ? ".json" : ".txt";
        flow = createPublishedFlow("owned-two-inputs", """
                id: owned-two-inputs
                version: "1.0"
                canonical_name: owned-two-inputs@1.0
                title: Two owned inputs
                status: published
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare both answers
                    type: command
                    instruction: |
                      printf '%s' > .hgsdlc/nodes/prepare/attempt-1/one.txt
                      printf '%s' > .hgsdlc/nodes/prepare/attempt-1/two.txt
                    execution_context: []
                    produced_artifacts:
                      - {scope: run, path: one.txt, required: true}
                      - {scope: run, path: two.txt, required: true}
                    expected_mutations: []
                    on_success: {transition: input}
                  - id: input
                    title: Answer
                    type: human_input
                    instruction: Fill both answers.
                    allowed_roles: [FLOW_CONFIGURATOR]
                    execution_context:
                      - {type: artifact_ref, node_id: prepare, path: one.txt, scope: run,
                         required: true, modifiable: true, transfer_mode: by_ref}
                      - {type: artifact_ref, node_id: prepare, path: two.txt, scope: run,
                         required: true, modifiable: true, transfer_mode: by_ref}
                    produced_artifacts:
                      - {scope: run, path: one.txt, required: true}
                      - {scope: run, path: two.txt, required: true}
                    expected_mutations: []
                    on_submit: {transition: complete}
                    on_rework: {transition: prepare}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(twoInputContent("one", "draft", json), twoInputContent("two", "draft", json))
                .replace("one.txt", "one" + suffix).replace("two.txt", "two" + suffix), "prepare").getCanonicalName();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        for (String phase : List.of("prepare", "input")) {
            var ready = queue.findOwnedRun(worker, runId).orElseThrow().fence();
            assertEquals(phase, ready.nodeId());
            assertEquals("input".equals(phase) ? Outcome.PAUSED : Outcome.ADVANCED, steps.processOwnedTickStep(ready));
        }
        var gate = jdbcTemplate.queryForMap("""
                SELECT id, resource_version FROM gate_instances WHERE run_id = ? AND gate_kind = 'HUMAN_INPUT'
                """, runId);
        var gateId = (UUID) gate.get("id");
        long gateVersion = ((Number) gate.get("resource_version")).longValue();
        String key = UUID.randomUUID().toString();
        Path root = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot())
                .resolve(".hgsdlc/nodes/input/attempt-1");
        if (failFirstAcceptance) {
            var once = new AtomicBoolean(true);
            OwnedGateInputRepository target = AopTestUtils.getUltimateTargetObject(gateInputFiles);
            doAnswer(call -> {
                boolean staged = (boolean) call.callRealMethod();
                assertTrue(staged);
                if (once.getAndSet(false)) {
                    throw new ru.hgd.sdlc.domain.shared.ConflictException("Simulated rollback after staging both files");
                }
                return true;
            }).when(target).stage(eq(runId), eq(gateId), any(), anyList());
            submitTwoInputFiles(gateId, gateVersion, key, "received").andExpect(status().isConflict());
            assertNull(jdbcTemplate.queryForObject("SELECT pending_gate_id FROM runs WHERE id = ?", UUID.class, runId));
            assertTrue(gatePayload(gateId).path("worker_commands").isMissingNode());
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM run_input_files WHERE gate_id = ?", Integer.class, gateId));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM idempotency_keys WHERE idempotency_key = ?", Integer.class, key));
            assertEquals("draft one", Files.readString(root.resolve("one.txt")));
            assertEquals("draft two", Files.readString(root.resolve("two.txt")));
        }
        submitTwoInputFiles(gateId, gateVersion, key, "received", json, unchangedSecond)
                .andExpect(status().isAccepted());
        return new TwoInputFiles(worker, runId, gateId, root.resolve("one" + suffix), root.resolve("two" + suffix));
    }

    private org.springframework.test.web.servlet.ResultActions submitTwoInputFiles(
            UUID gateId, long gateVersion, String key, String answerPrefix) throws Exception {
        return submitTwoInputFiles(gateId, gateVersion, key, answerPrefix, false, false);
    }

    private org.springframework.test.web.servlet.ResultActions submitTwoInputFiles(
            UUID gateId, long gateVersion, String key, String answerPrefix, boolean json,
            boolean unchangedSecond) throws Exception {
        var submission = objectMapper.createObjectNode().put("expected_gate_version", gateVersion);
        var files = submission.putArray("artifacts");
        for (String name : List.of("one", "two")) {
            String answer = twoInputContent(name, unchangedSecond && name.equals("two") ? "draft" : answerPrefix, json);
            files.addObject().put("artifact_key", name).put("path", name + (json ? ".json" : ".txt")).put("scope", "run")
                    .put("content_base64", Base64.getEncoder().encodeToString(answer.getBytes(StandardCharsets.UTF_8)));
        }
        return mockMvc.perform(post("/api/gates/{gateId}/submit-input", gateId)
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                .contentType("application/json").content(submission.toString()));
    }

    private String twoInputContent(String name, String prefix, boolean json) {
        if (!json) {
            return prefix + " " + name;
        }
        var form = objectMapper.createObjectNode().put("kind", "human-form");
        var field = form.putArray("fields").addObject().put("id", name).put("label", "Question " + name);
        if (prefix.equals("draft")) {
            field.putNull("value");
        } else {
            field.put("value", prefix + " " + name);
        }
        return form.toString();
    }

    @Test
    void startupClearsOnlyTheReplacementWorkersInterruptedRetryReservations() throws Exception {
        var firstWorker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID firstRun = UUID.fromString(createdData(submit()).path("run_id").asText());
        jdbcTemplate.update("UPDATE runs SET status = 'FAILED' WHERE id = ?", firstRun);
        assertTrue(registry.beginDrain(firstWorker));
        var otherWorker = registerWorker("worker-2", "compatible", settingsRevision());
        UUID otherRun = UUID.fromString(createdData(submit(Map.of(), UUID.randomUUID().toString())).path("run_id").asText());
        assertEquals(firstWorker.workerId(), queue.findOwner(firstRun).orElseThrow());
        assertEquals(otherWorker.workerId(), queue.findOwner(otherRun).orElseThrow());
        jdbcTemplate.update("UPDATE runs SET status = 'FAILED' WHERE id=?", otherRun);
        var manualRetry = beans.getBean(ru.hgd.sdlc.application.execution.RunManualRetryTxService.class);
        var reserved = manualRetry.reserveOwnedManualRetry(queue.findOwnedRun(firstWorker, firstRun).orElseThrow().fence());
        manualRetry.reserveOwnedManualRetry(queue.findOwnedRun(otherWorker, otherRun).orElseThrow().fence());
        assertEquals(reserved, queue.findOwnedRun(firstWorker, firstRun).orElseThrow().fence());
        assertNotNull(runRepository.findById(firstRun).orElseThrow().getExternalGateRetryReservedAt());
        assertNotNull(runRepository.findById(otherRun).orElseThrow().getExternalGateRetryReservedAt());

        var replacement = startOwnedInputWorker(firstWorker);
        assertTrue(startupRecovery.reconcileBeforeReady(replacement));
        var interrupted = runRepository.findById(firstRun).orElseThrow();
        var foreign = runRepository.findById(otherRun).orElseThrow();
        assertEquals(RunStatus.FAILED, interrupted.getStatus());
        assertEquals(RunStatus.FAILED, foreign.getStatus());
        assertNull(interrupted.getExternalGateRetryReservedAt());
        assertNotNull(foreign.getExternalGateRetryReservedAt());
    }

    @Test
    void ownedManualRetryRestoresTheFailedCheckpointAndQueuesOneNewAttempt() throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var earlier = persistEarlierSucceededAttempt(runId, "build");
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var initial = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(2).build();
        var checkpoint = checkpoints.preparePreAttemptCheckpoint(run, initial);
        assertTrue(nodeTransactions.recordStart(queued, new NodeExecutionTxService.AttemptPlan(initial.getId(), "ai", 2, checkpoint),
                new NodeExecutionTxService.SessionRef("isolated-retry", null, null, null)));
        Path readme = Path.of(run.getWorkspaceRoot()).resolve("main/README.md");
        Files.writeString(readme, "uncommitted edit from a failed attempt");
        var running = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals(StepResult.FAILURE_RECORDED, stepTransitions.finishOwnedFailure(running, new ru.hgd.sdlc.application.execution.exception.NodeFailureException(
                "AGENT_EXECUTION_FAILED", "Fixture failure", "node_execution_failed", Map.of())));
        var failureTerminal = queue.findDispatchable(worker, runId).orElseThrow().fence();
        assertEquals("complete", failureTerminal.nodeId());
        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(failureTerminal));
        var failedRun = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failedRun.getStatus());
        assertEquals("AGENT_EXECUTION_FAILED", failedRun.getErrorCode());
        var failed = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var admin = userRepository.findByUsername("admin").orElseThrow();

        var retried = ownedRunManualRetry.retry(failed, admin);
        assertEquals(RunStatus.QUEUED, retried.getStatus());
        assertNull(retried.getExternalGateRetryReservedAt());
        assertEquals("# Runtime integration test", Files.readString(readme).trim());
        assertEquals(worker.workerId(), queue.findOwner(runId).orElseThrow());
        assertEquals(queued.nodeId(), queue.findDispatchable(worker, runId).orElseThrow().fence().nodeId());
        var historicalFailure = attempts.findById(initial.getId()).orElseThrow();
        assertFalse(Boolean.TRUE.equals(historicalFailure.getCurrentLine()));
        assertEquals(checkpoint.sha(), historicalFailure.getPreAttemptSha());
        assertEquals(checkpoint.ref(), historicalFailure.getCheckpointRef());
        assertTrue(Boolean.TRUE.equals(attempts.findById(earlier.getId()).orElseThrow().getCurrentLine()));
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class, () -> ownedRunManualRetry.retry(failed, admin));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_retry_requested'",
                Integer.class, runId));
        var next = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(3).build();
        var nextCheckpoint = checkpoints.preparePreAttemptCheckpoint(retried, next);
        assertTrue(nodeTransactions.recordStart(queue.findOwnedRun(worker, runId).orElseThrow().fence(),
                new NodeExecutionTxService.AttemptPlan(next.getId(), "ai", 3, nextCheckpoint),
                new NodeExecutionTxService.SessionRef("isolated-retry-next", null, null, null)));
        assertTrue(Boolean.TRUE.equals(attempts.findById(next.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void onlyCurrentOwnerCanRecordTheMergeOutcomeOnce() throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "branch"))).path("run_id").asText());
        var firstRepo = runBindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).getFirst();
        runBindings.updatePublishState(runId, firstRepo.getAlias(), RunPublishStatus.SUCCEEDED, RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED, "source-sha", "https://scm.invalid/first/pulls/1", 1);
        runBindings.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(runId).alias("web")
                .repoUrl("https://scm.invalid/web.git").targetBranch("main").workBranch("work").selectionOrder(1)
                .publishStatus(RunPublishStatus.SUCCEEDED).pushStatus(RunPublishStatus.SUCCEEDED)
                .prStatus(RunPublishStatus.SUCCEEDED).prUrl("https://scm.invalid/web/pulls/2").prNumber(2)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        var other = registerWorker("worker-2", "compatible", settingsRevision());
        jdbcTemplate.update("UPDATE runs SET status = 'AWAITING_MERGE', publish_status = 'RUNNING' WHERE id = ?", runId);

        var waiting = queue.findOwnedAwaitingMerge(owner, null, 1).getFirst();
        assertEquals(runId, waiting.runId());
        assertTrue(queue.findOwnedAwaitingMerge(owner, runId, 1).isEmpty());
        assertTrue(queue.findOwnedAwaitingMerge(other, null, 1).isEmpty());
        var foreign = new RunWork(runId, other.workerId(), other.incarnationId(), waiting.resourceVersion(),
                waiting.nodeId(), waiting.attemptId());
        var merged = new RunPrStateView(firstRepo.getAlias(), "https://scm.invalid/first/pulls/1", 1, true, true, "sha-1", false);
        var open = new RunPrStateView("web", "https://scm.invalid/web/pulls/2", 2, false, false, null, false);
        var unavailable = new RunPrStateView("web", open.prUrl(), open.prNumber(), null, null, null, true);
        var partial = List.of(merged, open);
        assertFalse(publication.observeOwnedMerge(foreign, partial));
        assertTrue(runReadState(runId).pullRequests().isEmpty());
        var closed = new RunPrStateView(merged.alias(), merged.prUrl(), merged.prNumber(), false, true, null, false);
        assertTrue(publication.observeOwnedMerge(waiting, List.of(closed, unavailable)));
        assertEquals(RunStatus.AWAITING_MERGE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(List.of(closed, unavailable), runReadState(runId).pullRequests().orElseThrow());
        assertTrue(publication.observeOwnedMerge(waiting, List.of(merged, unavailable)));
        assertEquals(RunStatus.AWAITING_MERGE, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(List.of(merged, unavailable), runReadState(runId).pullRequests().orElseThrow());
        assertTrue(publication.observeOwnedMerge(waiting, partial));
        assertEquals(partial, runReadState(runId).pullRequests().orElseThrow());
        long partialRevision = runReadState(runId).sectionRevisions().get("pullRequests");
        long revision = runReadRevision(runId);
        assertTrue(publication.observeOwnedMerge(waiting, partial));
        assertEquals(revision, runReadRevision(runId));
        assertEquals(partialRevision, runReadState(runId).sectionRevisions().get("pullRequests"));
        assertEquals(waiting, queue.findOwnedAwaitingMerge(owner, null, 1).getFirst());

        var replacement = replaceOwnedInputWorker(owner);
        assertTrue(queue.findOwnedAwaitingMerge(owner, null, 1).isEmpty());
        assertFalse(publication.observeOwnedMerge(waiting, partial));
        var current = queue.findOwnedAwaitingMerge(replacement, null, 1).getFirst();
        // A PR may have been replaced without changing the execution fence.
        runBindings.updatePublishState(runId, "web", RunPublishStatus.SUCCEEDED, RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED, "source-sha", "https://scm.invalid/web/pulls/3", 3);
        assertTrue(runReadState(runId).pullRequests().isEmpty());
        var stale = List.of(merged, new RunPrStateView("web", open.prUrl(), open.prNumber(), true, true, "sha-2", false));
        assertFalse(publication.observeOwnedMerge(current, stale));
        assertEquals(RunStatus.AWAITING_MERGE, runRepository.findById(runId).orElseThrow().getStatus());
        assertTrue(runReadState(runId).pullRequests().isEmpty());
        var complete = List.of(merged, new RunPrStateView("web", "https://scm.invalid/web/pulls/3", 3, true, true, "sha-3", false));
        assertTrue(publication.observeOwnedMerge(current, complete));
        assertFalse(publication.observeOwnedMerge(current, complete));
        assertFalse(publication.observeOwnedMerge(current,
                List.of(merged, new RunPrStateView("web", "https://scm.invalid/web/pulls/3", 3, false, true, null, false))));
        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(complete, runReadState(runId).pullRequests().orElseThrow());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM audit_events WHERE run_id = ? AND event_type = 'publish_pr_group_merged'
                """, Integer.class, runId));
    }

    private long runReadRevision(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT revision FROM run_read_revisions WHERE run_id = ?", Long.class, runId);
    }

    private RunReadState runReadState(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT revision, read_state_json FROM run_read_revisions WHERE run_id = ?",
                (rs, row) -> RunReadState.read(runId, rs.getLong(1), rs.getString(2)).orElseThrow(), runId);
    }

    @Test
    void ownedTerminalRollsBackItsAttemptAndPublishesOnlyOnceAfterRetry() throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "local"))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(owner, runId).orElseThrow().fence();
        assertEquals("complete", queued.nodeId());
        var previous = new RunWork(runId, owner.workerId(), UUID.randomUUID(), queued.resourceVersion(),
                queued.nodeId(), queued.attemptId());
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(previous));

        var failStart = new AtomicBoolean(true);
        var tx = AopTestUtils.<NodeExecutionTxService>getUltimateTargetObject(nodeTransactions);
        doAnswer(call -> {
            boolean recorded = (boolean) call.callRealMethod();
            if (recorded && failStart.getAndSet(false)) {
                throw new IllegalStateException("Terminal attempt transaction rolled back");
            }
            return recorded;
        }).when(tx).recordStart(eq(queued), any(), isNull());
        assertThrows(IllegalStateException.class, () -> steps.processOwnedTickStep(queued));
        assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());
        assertTrue(attempts.findByRunIdOrderByStartedAtAsc(runId).isEmpty());

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(queued));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        var publishing = queue.findDispatchable(owner, runId).orElseThrow();
        assertEquals(RunWorkerQueueRepository.DispatchableRun.Stage.WAITING_PUBLISH, publishing.stage());
        var terminalAttempts = attempts.findByRunIdOrderByStartedAtAsc(runId);
        assertEquals(1, terminalAttempts.size());
        assertEquals("SUCCEEDED", terminalAttempts.getFirst().getStatus().name());
        assertEquals(terminalAttempts.getFirst().getId(), publishing.fence().attemptId());

        runPublication.publishOwned(publishing.fence());
        runPublication.publishOwned(publishing.fence());
        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_completed'
                """, Integer.class, runId));
    }

    @Test
    void ownedTerminalOnFailureFinishesWithoutPublication() throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        beans.getBean(AuditTxService.class).appendAudit(runId, null, null, "transition_applied", ActorType.SYSTEM,
                "runtime", Map.of("transition", "on_failure"));
        var queued = queue.findOwnedRun(owner, runId).orElseThrow().fence();

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(queued));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued));
        assertTrue(queue.findDispatchable(owner, runId).isEmpty());
        var finished = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, finished.getStatus());
        assertEquals("SKIPPED", finished.getPublishStatus().name());
        var terminalAttempts = attempts.findByRunIdOrderByStartedAtAsc(runId);
        assertEquals(1, terminalAttempts.size());
        assertEquals("SUCCEEDED", terminalAttempts.getFirst().getStatus().name());
    }

    @Test
    void ownedDebugRestoresOneOperationAcrossWorkerReplacementsAndDispatchesOneAttempt() throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        var draft = createDraftFlow("owned-debug", """
                id: owned-debug
                version: "1.0"
                canonical_name: owned-debug@1.0
                title: Owned debug
                status: draft
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare
                    type: command
                    instruction: printf 'work' > debug.txt
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "prepare", PublicationStatus.DRAFT);
        long draftVersion = draft.getResourceVersion();
        flow = draft.getCanonicalName();
        UUID runId = UUID.fromString(createdData(submit(Map.of("debug_mode", true,
                "expected_draft_resource_version", draftVersion))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var anchor = attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "prepare").getFirst();
        assertNotNull(anchor.getCheckpointRef());
        Path output = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main", "debug.txt");
        assertEquals("work", Files.readString(output));

        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var oldPublication = queue.findOwnedRun(owner, runId).orElseThrow();
        assertEquals(RunStatus.WAITING_PUBLISH, oldPublication.status());
        var actor = userRepository.findByUsername("admin").orElseThrow();
        stops.requestStop(runId, actor, ignored -> {});
        assertTrue(stopFinalizer.finishStop(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var stopped = queue.findOwnedRun(owner, runId).orElseThrow();
        assertEquals(RunStatus.CANCELLED, stopped.status());
        var continuation = beans.getBean(DebugContinuationService.class);
        doThrow(new IllegalStateException("restore interrupted")).doCallRealMethod()
                .when(revisitWorkspace).restoreCheckpoint(any(), any());
        String requestKey = UUID.randomUUID().toString();
        assertThrows(IllegalStateException.class, () -> continuation.continueOwned(stopped.fence(), stopped.status(),
                requestKey, anchor.getId(), draftVersion, stopped.fence().resourceVersion(), actor));
        var interrupted = continuation.current(runId, actor);
        assertEquals(DebugContinuationStatus.NEEDS_RESTORE, interrupted.getStatus());

        var replacement = replaceOwnedInputWorker(owner);
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class, () -> continuation.retryOwned(stopped.fence(),
                stopped.status(), interrupted.getId(), actor));
        var current = queue.findOwnedRun(replacement, runId).orElseThrow();
        var ownerTransport = mock(RunOwnerDebugContinuation.class);
        String authorization = "Bearer " + token;
        when(ownerTransport.retryRestore(runId, interrupted.getId(), authorization)).thenAnswer(request -> {
            continuation.retryOwned(current.fence(), current.status(), interrupted.getId(), actor);
            throw new RunWorkerUnavailableException("Worker reply was lost");
        });
        var routed = new RoutedDebugContinuation(beans.getBean(AuthorizationService.class),
                beans.getBean(DebugContinuationRepository.class), beans.getBean(JsonPayloads.class),
                ownerTransport, beans.getBean(DebugContinuationReceipts.class));
        var recovered = routed.retryRestore(runId, interrupted.getId(), actor, authorization);
        verify(ownerTransport).retryRestore(runId, interrupted.getId(), authorization);
        assertEquals(interrupted.getId(), recovered.operationId());
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH, recovered.status());
        assertFalse(Files.exists(output));
        runPublication.publishOwned(oldPublication.fence());
        assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());
        assertFalse(auditEventRepository.existsByRunIdAndEventType(runId, "publish_started"));

        var finalWorker = startOwnedInputWorker(replacement);
        assertTrue(startupRecovery.reconcileBeforeReady(finalWorker));
        var queuedAfterRestart = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, queuedAfterRestart.getStatus());
        assertEquals("executor_capacity", queuedAfterRestart.getQueuedReason());
        var pendingDispatch = continuation.current(runId, actor);
        assertEquals(interrupted.getId(), pendingDispatch.getId());
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH, pendingDispatch.getStatus());
        assertEquals(1, attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "prepare").size());
        assertTrue(registry.markReady(finalWorker, settingsRevision()));
        var scheduled = queue.findDispatchable(finalWorker, runId).orElseThrow().fence();
        assertEquals("prepare", scheduled.nodeId());
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(scheduled));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(scheduled));
        assertEquals("work", Files.readString(output));
        var receipt = continuation.current(runId, actor);
        assertEquals(interrupted.getId(), receipt.getId());
        assertEquals(DebugContinuationStatus.COMMITTED, receipt.getStatus());
        assertEquals(2, attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "prepare").size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"shared_run_session", "isolated_attempt_sessions"})
    void ownedDebugRestartStartsExactlyOneNewAiSession(String sessionMode) throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        var draft = createDraftFlow("restart-debug", """
                id: restart-debug
                version: "1.0"
                canonical_name: restart-debug@1.0
                title: Debug restart
                start_node_id: work
                failure_node_id: failed
                nodes:
                  - id: work
                    title: Work
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: '[[FAIL]]'
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                  - id: failed
                    title: Failed
                    type: terminal
                    terminal_status: failed
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "work", PublicationStatus.DRAFT);
        flow = draft.getCanonicalName();
        UUID runId = UUID.fromString(createdData(submit(Map.of("debug_mode", true,
                "ai_session_mode", sessionMode, "expected_draft_resource_version", draft.getResourceVersion())))
                .path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        AcpRuntimePort acp = spy(beans.getBean(AcpRuntimePort.class));
        var starter = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);
        useAcpFixture(starter, null);
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        if (runRepository.findById(runId).orElseThrow().getStatus() == RunStatus.QUEUED) {
            assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        }
        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.FAILED, failed.getStatus(), failed.getErrorMessage());
        var anchor = attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work").getFirst();
        assertNotNull(anchor.getCheckpointRef());
        String oldSession = anchor.getAgentSessionId();
        assertNotNull(oldSession);
        failed.setRunSessionId(oldSession);
        runRepository.save(failed);
        Path readme = Path.of(failed.getWorkspaceRoot(), "main", "README.md");
        String original = Files.readString(readme);
        Files.writeString(readme, "uncommitted change after checkpoint");
        draft.setFlowYaml(draft.getFlowYaml().replace("[[FAIL]]", "continue successfully"));
        draft = flowVersionRepository.save(draft);
        var actor = userRepository.findByUsername("admin").orElseThrow();
        var continuation = beans.getBean(DebugContinuationService.class);
        var stopped = queue.findOwnedRun(owner, runId).orElseThrow();
        var operation = continuation.continueOwned(stopped.fence(), stopped.status(), "restart-key", anchor.getId(),
                draft.getResourceVersion(), stopped.fence().resourceVersion(), actor);
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH, operation.status());
        assertEquals(original, Files.readString(readme));
        verify(revisitWorkspace).restoreCheckpoint(any(), any());

        var replacement = startOwnedInputWorker(owner);
        assertTrue(startupRecovery.reconcileBeforeReady(replacement));
        assertTrue(registry.markReady(replacement, settingsRevision()));
        var queued = queue.findOwnedRun(replacement, runId).orElseThrow();
        assertEquals(RunStatus.QUEUED, queued.status());
        assertEquals(operation, continuation.retryOwned(queued.fence(), queued.status(), operation.operationId(), actor));
        assertEquals(operation, continuation.retryOwned(queued.fence(), queued.status(), operation.operationId(), actor));
        clearInvocations(acp);
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queued.fence()));
        assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(queued.fence()));
        var turn = org.mockito.ArgumentCaptor.forClass(AcpRuntimePort.NodeTurnRequest.class);
        verify(acp).prepareNodeTurn(turn.capture());
        assertEquals(AcpSessionOperation.NEW_SESSION, turn.getValue().sessionOperation());
        assertNull(turn.getValue().sessionId());
        assertTrue(turn.getValue().node().instruction().contains("continue successfully"));
        var nodeAttempts = attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "work");
        assertEquals(2, nodeAttempts.size());
        assertEquals(NodeExecutionStatus.SUCCEEDED, nodeAttempts.getFirst().getStatus());
        assertNotEquals(oldSession, nodeAttempts.getFirst().getAgentSessionId());
        assertFalse(nodeAttempts.getLast().getCurrentLine());
        assertEquals(DebugContinuationStatus.COMMITTED, continuation.current(runId, actor).getStatus());
        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(queue.findOwnedRun(replacement, runId).orElseThrow().fence()));
        var publish = queue.findOwnedRun(replacement, runId).orElseThrow();
        if (publish.status() == RunStatus.WAITING_PUBLISH) {
            runPublication.publishOwned(publish.fence());
        }
        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        verify(revisitWorkspace, times(1)).restoreCheckpoint(any(), any());
    }

    @Test
    void ownedStartupKeepsInterruptedDebugRestoreForExplicitRetry() throws Exception {
        var owner = registerWorker("worker-1", "compatible", settingsRevision());
        var draft = createDraftFlow("owned-debug-startup", """
                id: owned-debug-startup
                version: "1.0"
                canonical_name: owned-debug-startup@1.0
                title: Owned debug startup
                status: draft
                start_node_id: prepare
                failure_node_id: complete
                nodes:
                  - id: prepare
                    title: Prepare
                    type: command
                    instruction: printf 'work' > debug.txt
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "prepare", PublicationStatus.DRAFT);
        flow = draft.getCanonicalName();
        long draftVersion = draft.getResourceVersion();
        UUID runId = UUID.fromString(createdData(submit(Map.of("debug_mode", true,
                "expected_draft_resource_version", draftVersion))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        assertEquals(Outcome.ADVANCED, steps.processOwnedTickStep(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var anchor = attempts.findByRunIdAndNodeIdOrderByAttemptNoDesc(runId, "prepare").getFirst();
        Path repository = Path.of(runRepository.findById(runId).orElseThrow().getWorkspaceRoot(), "main");
        Path output = repository.resolve("debug.txt");
        String pin = runFixtureCommand(repository, "git", "rev-parse", anchor.getCheckpointRef());

        var actor = userRepository.findByUsername("admin").orElseThrow();
        stops.requestStop(runId, actor, ignored -> {});
        assertTrue(stopFinalizer.finishStop(queue.findOwnedRun(owner, runId).orElseThrow().fence()));
        var stopped = queue.findOwnedRun(owner, runId).orElseThrow();
        var continuation = beans.getBean(DebugContinuationService.class);
        doThrow(new AssertionError("owner interrupted after marking RESTORING")).doCallRealMethod()
                .when(revisitWorkspace).restoreCheckpoint(any(), any());
        String key = UUID.randomUUID().toString();
        assertThrows(AssertionError.class, () -> continuation.continueOwned(stopped.fence(), stopped.status(),
                key, anchor.getId(), draftVersion, stopped.fence().resourceVersion(), actor));
        var interrupted = continuation.current(runId, actor);
        assertEquals(DebugContinuationStatus.RESTORING, interrupted.getStatus());
        var debugTx = beans.getBean(DebugContinuationTxService.class);
        assertFalse(debugTx.reconcileInterruptedRestore(stopped.fence(), stopped.status()));

        var registration = registry.findByWorkerId(owner.workerId()).orElseThrow().registration();
        var replacement = new Identity(owner.workerId(), UUID.randomUUID());
        var session = new WorkerRegistrationSession(replacement, registration.endpoint(), registration.workspaceRoot(),
                registration.executionProfileKey(), registry, () -> 2, () -> true, () -> true);
        session.registerStarting();
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?",
                settingsRevision(), replacement.workerId());
        assertTrue(startupRecovery.reconcileBeforeReady(owner));
        assertEquals(DebugContinuationStatus.RESTORING, continuation.current(runId, actor).getStatus());
        assertTrue(session.publishReady(settingsRevision(), startupRecovery::reconcileBeforeReady));

        var recovered = continuation.current(runId, actor);
        assertEquals(DebugContinuationStatus.NEEDS_RESTORE, recovered.getStatus());
        assertEquals("RESTORE_INTERRUPTED", recovered.getFailureCode());
        assertEquals(interrupted.getId(), recovered.getId());
        assertEquals(key, recovered.getRequestKey());
        assertEquals(anchor.getId(), recovered.getCheckpointNodeExecutionId());
        assertEquals(interrupted.getFrozenPayloadJson(), recovered.getFrozenPayloadJson());
        assertEquals(pin, runFixtureCommand(repository, "git", "rev-parse", anchor.getCheckpointRef()));
        assertEquals("work", Files.readString(output));
        verify(revisitWorkspace).restoreCheckpoint(any(), any());
        var current = queue.findOwnedRun(replacement, runId).orElseThrow();
        assertEquals(RunStatus.CANCELLED, current.status());
        assertEquals(stopped.fence().resourceVersion(), current.fence().resourceVersion());

        var retry = continuation.retryOwned(current.fence(), current.status(), recovered.getId(), actor);
        assertEquals(recovered.getId(), retry.operationId());
        assertEquals(DebugContinuationStatus.NEEDS_DISPATCH, retry.status());
        assertFalse(Files.exists(output));
    }

    @Test
    void pushIntentKeepsTheOriginalMissingRefAndRejectsLateCompletion() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "branch"))).path("run_id").asText());
        jdbcTemplate.update("UPDATE runs SET status = 'WAITING_PUBLISH', publish_status = 'RUNNING' WHERE id = ?", runId);
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        String sha = "a".repeat(40);
        String changedRemote = "b".repeat(40);
        var reserved = publication.reserveOwnedPush(work, "main", sha, null).orElseThrow();
        assertEquals(sha, reserved.commitSha());
        assertNull(reserved.expectedRemoteSha());
        assertEquals(RunPublishStatus.RUNNING, reserved.status());
        assertEquals(reserved, publication.reserveOwnedPush(work, "main", sha, changedRemote).orElseThrow());
        assertTrue(publication.finishOwnedPush(work, "main", reserved, RunPublishStatus.UNKNOWN));

        var replacement = replaceOwnedInputWorker(worker);
        assertFalse(publication.finishOwnedPush(work, "main", reserved, RunPublishStatus.SUCCEEDED));
        var current = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        var pending = publication.reserveOwnedPush(current, "main", sha, changedRemote).orElseThrow();
        assertNull(pending.expectedRemoteSha());
        assertEquals(RunPublishStatus.UNKNOWN, pending.status());
        jdbcTemplate.update("UPDATE run_repositories SET resource_version = resource_version + 1 WHERE run_id = ? AND alias = 'main'", runId);
        assertFalse(publication.finishOwnedPush(current, "main", pending, RunPublishStatus.SUCCEEDED));
        var refreshed = publication.reserveOwnedPush(current, "main", sha, changedRemote).orElseThrow();
        assertTrue(publication.finishOwnedPush(current, "main", refreshed, RunPublishStatus.SUCCEEDED));
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, String.class, runId));
        assertEquals(64, jdbcTemplate.queryForObject("""
                SELECT character_maximum_length FROM information_schema.columns
                WHERE table_name = 'run_repositories' AND column_name = 'push_expected_remote_sha'
                """, Integer.class));

        publication.markPublishFailed(runId, "create_pr", "PR_STATE_UNAVAILABLE", "Fixture failed after push");
        var failed = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var retried = ownedRunPublicationRetry.retry(failed, admin);
        assertEquals(RunStatus.WAITING_PUBLISH, retried.getStatus());
        assertEquals(RunPublishStatus.PENDING, retried.getPublishStatus());
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, String.class, runId));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void manualRetryReconcilesThePinnedPushAfterRestartAndLostScmReply(boolean interruptedBeforeRecording) throws Exception {
        Path remote = initGitRemoteRepo(tempDir.resolve("uncertain-push"));
        projectId = createProject(remote.toUri().toString()).getId();
        Path gitUpdates = remote.resolve("received-ref-updates");
        Path hook = remote.resolve("hooks/post-receive");
        Files.writeString(hook, """
                #!/bin/sh
                git_dir="$(git rev-parse --absolute-git-dir)"
                cat >> "$git_dir/received-ref-updates"
                """);
        assertTrue(hook.toFile().setExecutable(true));

        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "branch"))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var terminal = queue.findDispatchable(worker, runId).orElseThrow().fence();
        assertEquals(Outcome.PAUSED, steps.processOwnedTickStep(terminal));
        assertEquals(RunStatus.WAITING_PUBLISH, publication.markPublishRunning(runId).getStatus());
        var work = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var repo = publicationWorkspaces.repositoriesForRun(run).getFirst();
        runFixtureCommand(repo.root(), "git", "-c", "user.name=fixture", "-c", "user.email=fixture@example.com",
                "commit", "--allow-empty", "-m", "reserved publication");
        String reservedSha = runFixtureCommand(repo.root(), "git", "rev-parse", "HEAD");
        var sent = new AtomicBoolean();
        var lostObservation = new AtomicBoolean();
        doAnswer(call -> {
            if (!interruptedBeforeRecording && sent.get() && lostObservation.compareAndSet(false, true)) {
                throw new RunBranchSyncService.BranchSyncException("remote_ref", "PUBLISH_REMOTE_REF_UNAVAILABLE", "Lost SCM reply");
            }
            return call.callRealMethod();
        }).when(branchSync).readRemoteHead(eq(run), eq(repo), eq("origin"), eq(repo.workBranch()));
        doAnswer(call -> {
            call.callRealMethod();
            sent.set(true);
            if (interruptedBeforeRecording) {
                throw new AssertionError("Previous worker exited before recording the push outcome");
            }
            throw new RunBranchSyncService.BranchSyncException("push", "PUBLISH_PUSH_UNCONFIRMED", "Lost SCM reply");
        }).when(branchSync).pushCommitWithLease(eq(run), eq(repo), eq("origin"), eq(repo.workBranch()), eq(reservedSha),
                isNull(), eq(false));

        Runnable push = () -> runPublication.reconcileOwnedPush(work, run, repo, reservedSha);
        if (interruptedBeforeRecording) {
            assertThrows(AssertionError.class, push::run);
        } else {
            assertThrows(RuntimeException.class, push::run);
        }
        assertTrue(sent.get());
        String ref = "refs/heads/" + repo.workBranch();
        var firstRemoteEffect = List.of("0".repeat(40) + " " + reservedSha + " " + ref);
        assertEquals(firstRemoteEffect, Files.readAllLines(gitUpdates));
        assertEquals(reservedSha, runFixtureCommand(remote, "git", "rev-parse", ref));
        String unconfirmedStatus = interruptedBeforeRecording ? "RUNNING" : "UNKNOWN";
        assertEquals(unconfirmedStatus, jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, String.class, runId));
        assertEquals(Optional.of(reservedSha), branchSync.readRemoteHead(run, repo, "origin", repo.workBranch()));
        runFixtureCommand(repo.root(), "git", "-c", "user.name=fixture", "-c", "user.email=fixture@example.com",
                "commit", "--allow-empty", "-m", "new local head");
        String newHead = runFixtureCommand(repo.root(), "git", "rev-parse", "HEAD");
        assertNotEquals(reservedSha, newHead);

        var replacement = startOwnedInputWorker(worker);
        assertTrue(startupRecovery.reconcileBeforeReady(replacement));
        var recovered = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.PUBLISH_FAILED, recovered.getStatus());
        assertEquals(RunPublishStatus.FAILED, recovered.getPublishStatus());
        assertEquals("PUBLISH_INTERRUPTED", recovered.getErrorCode());
        var savedIntent = jdbcTemplate.queryForMap("""
                SELECT publish_commit_sha, push_expected_remote_sha, push_status
                FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, runId);
        assertEquals(reservedSha, savedIntent.get("publish_commit_sha"));
        assertNull(savedIntent.get("push_expected_remote_sha"));
        assertEquals(unconfirmedStatus, savedIntent.get("push_status"));
        assertTrue(queue.findOwnedRun(worker, runId).isEmpty());
        assertTrue(registry.markReady(replacement, settingsRevision()));
        assertTrue(queue.findDispatchable(replacement, runId).isEmpty());
        assertEquals(firstRemoteEffect, Files.readAllLines(gitUpdates));

        var failed = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var retried = ownedRunPublicationRetry.retry(failed, admin);
        assertEquals(RunStatus.WAITING_PUBLISH, retried.getStatus());
        assertEquals(RunPublishStatus.PENDING, retried.getPublishStatus());
        var resumed = queue.findDispatchable(replacement, runId).orElseThrow().fence();
        runPublication.publishOwned(resumed);
        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals("SUCCEEDED", jdbcTemplate.queryForObject("""
                SELECT push_status FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, String.class, runId));
        assertEquals(Optional.of(reservedSha), branchSync.readRemoteHead(run, repo, "origin", repo.workBranch()));
        assertEquals(firstRemoteEffect, Files.readAllLines(gitUpdates));
        assertEquals(reservedSha, runFixtureCommand(remote, "git", "rev-parse", ref));
        verify(branchSync, times(1)).pushCommitWithLease(any(), eq(repo), eq("origin"), eq(repo.workBranch()), anyString(),
                nullable(String.class), eq(false));
    }

    @Test
    void ownedPublicationCompletesThroughItsPersistedPushIntent() throws Exception {
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "branch"))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var run = runRepository.findById(runId).orElseThrow();
        var repo = publicationWorkspaces.repositoriesForRun(run).getFirst();
        Files.writeString(repo.root().resolve("result.txt"), "owner publication");
        jdbcTemplate.update("UPDATE runs SET status = 'WAITING_PUBLISH', publish_status = 'PENDING' WHERE id = ?", runId);
        var work = queue.findDispatchable(worker, runId).orElseThrow().fence();

        runPublication.publishOwned(work);

        var completed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.COMPLETED, completed.getStatus());
        var saved = jdbcTemplate.queryForMap("""
                SELECT publish_commit_sha, push_expected_remote_sha, push_status
                FROM run_repositories WHERE run_id = ? AND alias = 'main'
                """, runId);
        assertEquals("SUCCEEDED", saved.get("push_status"));
        assertNull(saved.get("push_expected_remote_sha"));
        assertEquals(Optional.of(saved.get("publish_commit_sha")), branchSync.readRemoteHead(completed, repo, "origin", repo.workBranch()));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'publish_push_reserved'
                """, Integer.class, runId));
    }

    @Test
    void ownedPublicationRetriesOnlyTheAliasWhoseRemoteLeaseWasBroken() throws Exception {
        Path mainRemote = initGitRemoteRepo(tempDir.resolve("publish-main"));
        Path otherRemote = initGitRemoteRepo(tempDir.resolve("publish-other"));
        projectId = createProject(mainRemote.toUri().toString()).getId();
        var now = OffsetDateTime.now();
        jdbcTemplate.update("""
                INSERT INTO project_repositories
                    (id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version)
                VALUES (?, ?, 'other', ?, 'main', ?, ?, 0)
                """, UUID.randomUUID(), projectId, otherRemote.toUri().toString(), now, now);
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit(Map.of("publish_mode", "branch",
                "repository_aliases", List.of("main", "other"), "flow_repository_alias", "main"))).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var run = runRepository.findById(runId).orElseThrow();
        var repos = publicationWorkspaces.repositoriesForRun(run);
        assertEquals(List.of("main", "other"), repos.stream().map(repo -> repo.alias()).toList());
        var main = repos.getFirst();
        var other = repos.getLast();
        String mainRef = "refs/heads/" + main.workBranch();
        String otherRef = "refs/heads/" + other.workBranch();
        String expectedOther = runFixtureCommand(otherRemote, "git", "rev-parse", "refs/heads/main");
        runFixtureCommand(otherRemote, "git", "update-ref", otherRef, expectedOther);
        assertEquals(Optional.empty(), branchSync.readRemoteHead(run, main, "origin", main.workBranch()));
        Files.writeString(main.root().resolve("result.txt"), "main result");
        Files.writeString(other.root().resolve("result.txt"), "other result");
        var deletedBeforePush = new AtomicBoolean();
        doAnswer(call -> {
            if (deletedBeforePush.compareAndSet(false, true)) {
                // The worker has stored the original lease. A concurrent writer now deletes the remote ref.
                runFixtureCommand(otherRemote, "git", "update-ref", "-d", otherRef, expectedOther);
            }
            return call.callRealMethod();
        }).when(branchSync).pushCommitWithLease(any(), eq(other), eq("origin"), eq(other.workBranch()),
                anyString(), eq(expectedOther), eq(false));
        jdbcTemplate.update("UPDATE runs SET status = 'WAITING_PUBLISH', publish_status = 'PENDING' WHERE id = ?", runId);

        runPublication.publishOwned(queue.findDispatchable(worker, runId).orElseThrow().fence());

        var failed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.PUBLISH_FAILED, failed.getStatus());
        assertEquals("PUBLISH_REMOTE_CHANGED", failed.getErrorCode());
        assertTrue(deletedBeforePush.get());
        String selectIntent = """
                SELECT publish_commit_sha, push_expected_remote_sha, push_status
                FROM run_repositories WHERE run_id = ? AND alias = ?
                """;
        var mainIntent = jdbcTemplate.queryForMap(selectIntent, runId, "main");
        var otherIntent = jdbcTemplate.queryForMap(selectIntent, runId, "other");
        assertEquals("SUCCEEDED", mainIntent.get("push_status"));
        assertNull(mainIntent.get("push_expected_remote_sha"));
        assertEquals(mainIntent.get("publish_commit_sha"), runFixtureCommand(mainRemote, "git", "rev-parse", mainRef));
        assertEquals("FAILED", otherIntent.get("push_status"));
        assertEquals(expectedOther, otherIntent.get("push_expected_remote_sha"));
        String otherCommit = (String) otherIntent.get("publish_commit_sha");
        assertNotNull(otherCommit);
        assertEquals(Optional.empty(), branchSync.readRemoteHead(failed, other, "origin", other.workBranch()));

        String competingCommit = runFixtureCommand(otherRemote, "git", "-c", "user.name=fixture",
                "-c", "user.email=fixture@example.com", "commit-tree", expectedOther + "^{tree}", "-m", "competing publication");
        runFixtureCommand(otherRemote, "git", "update-ref", otherRef, competingCommit);
        var admin = userRepository.findByUsername("admin").orElseThrow();
        ownedRunPublicationRetry.retry(queue.findOwnedRun(worker, runId).orElseThrow().fence(), admin);
        runPublication.publishOwned(queue.findDispatchable(worker, runId).orElseThrow().fence());
        var stillFailed = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.PUBLISH_FAILED, stillFailed.getStatus());
        assertEquals("PUBLISH_REMOTE_CHANGED", stillFailed.getErrorCode());
        assertEquals(competingCommit, runFixtureCommand(otherRemote, "git", "rev-parse", otherRef));
        assertEquals(otherIntent, jdbcTemplate.queryForMap(selectIntent, runId, "other"));

        runFixtureCommand(otherRemote, "git", "update-ref", otherRef, expectedOther);
        runFixtureCommand(other.root(), "git", "-c", "user.name=fixture", "-c", "user.email=fixture@example.com",
                "commit", "--allow-empty", "-m", "new local head after failed push");
        assertNotEquals(otherCommit, runFixtureCommand(other.root(), "git", "rev-parse", "HEAD"));
        ownedRunPublicationRetry.retry(queue.findOwnedRun(worker, runId).orElseThrow().fence(), admin);

        runPublication.publishOwned(queue.findDispatchable(worker, runId).orElseThrow().fence());

        assertEquals(RunStatus.COMPLETED, runRepository.findById(runId).orElseThrow().getStatus());
        assertEquals(mainIntent, jdbcTemplate.queryForMap(selectIntent, runId, "main"));
        assertEquals(mainIntent.get("publish_commit_sha"), runFixtureCommand(mainRemote, "git", "rev-parse", mainRef));
        var retriedIntent = jdbcTemplate.queryForMap(selectIntent, runId, "other");
        assertEquals("SUCCEEDED", retriedIntent.get("push_status"));
        assertEquals(otherCommit, retriedIntent.get("publish_commit_sha"));
        assertEquals(expectedOther, retriedIntent.get("push_expected_remote_sha"));
        assertEquals(otherCommit, runFixtureCommand(otherRemote, "git", "rev-parse", otherRef));
        verify(branchSync).pushCommitWithLease(any(), eq(main), eq("origin"), eq(main.workBranch()),
                anyString(), isNull(), eq(false));
        verify(branchSync, times(2)).pushCommitWithLease(any(), eq(other), eq("origin"), eq(other.workBranch()),
                eq(otherCommit), eq(expectedOther), eq(false));
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'publish_push_reserved'
                """, Integer.class, runId));
    }

    private Identity replaceOwnedInputWorker(Identity worker) {
        var replacement = startOwnedInputWorker(worker);
        assertTrue(registry.markReady(replacement, settingsRevision()));
        return replacement;
    }

    private Identity startOwnedInputWorker(Identity worker) {
        var prior = registry.findByWorkerId(worker.workerId()).orElseThrow().registration();
        var replacement = new Identity(worker.workerId(), UUID.randomUUID());
        assertTrue(registry.replaceStarting(new Registration(replacement, prior.endpoint(), prior.workspaceRoot(),
                prior.executionProfileKey(), prior.capacity()), worker.incarnationId()));
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?", settingsRevision(), worker.workerId());
        return replacement;
    }

    private JsonNode gatePayload(UUID gateId) throws Exception {
        return objectMapper.readTree(jdbcTemplate.queryForObject("SELECT payload_json FROM gate_instances WHERE id = ?",
                String.class, gateId));
    }

    private record TwoInputFiles(Identity worker, UUID runId, UUID gateId, Path first, Path second) {}

    private enum InputInterruption {
        RETRY, CONFLICT, STOP, RESTART_DURING_STOP, UNSUPPORTED_SCHEMA, ACCEPT_ROLLBACK,
        COMPACT_RETRY, COMPACT_STOP, COMPACT_CONFLICT, RESET_PARTIAL_RETRY, RESET_COMPLETE_RETRY, RESET_STOP,
        INVALID_RESET_RETRY
    }

    @Test
    void ownedAiClarificationPreservesActiveTimeAndCompletesItsOriginalAttempt() throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        var scheduleId = createSchedule();
        var trigger = mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse();
        UUID runId = UUID.fromString(objectMapper.readTree(trigger.getContentAsString()).path("data").path("last_run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId(queued.nodeId()).nodeKind("ai").attemptNo(1).build();
        var acp = mock(AcpRuntimePort.class);
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
            AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
            assertEquals(1, request.clarificationTurn().turnNo());
            var summary = workspacePaths.nodeExecutionRoot(run, attempt).resolve("step-summary.json");
            return new AcpPreparedTurn("clarification-session", null, () -> {
                try {
                    Files.writeString(summary, """
                            {"step_id":"build","attempt":1,"status":"needs_input","actions":[],
                             "clarification":{"form":{"kind":"human-form","version":"1","title":"Question",
                             "fields":[{"id":"answer","type":"text","label":"What should change?",
                                        "required":true,"value":null}]}}}
                            """);
                    Thread.sleep(25);
                } catch (Exception ex) {
                    throw new AssertionError(ex);
                }
                return new AcpTurnResult("clarification-session", null, "end_turn", "question written");
            }, () -> {});
        });
        doCallRealMethod().when(acp).prompt(any());
        var starter = new OwnedAcpAttemptStart(acp, nodeTransactions, preparation, checkpoints);
        useAcpFixture(starter, null);

        assertEquals(StepResult.WAITING_FOR_GATE, aiNodes.execute(new OwnedNodeStep(queued, run, node, attempt)));
        var waitingRun = runRepository.findById(runId).orElseThrow();
        assertEquals("WAITING_GATE", waitingRun.getStatus().name());
        var waitingAttempt = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
        assertNotNull(waitingAttempt.getClarificationActiveMillis());
        assertTrue(waitingAttempt.getClarificationActiveMillis() >= 25);
        var gate = jdbcTemplate.queryForMap("""
                SELECT id, resource_version FROM gate_instances WHERE node_execution_id = ?
                """, attempt.getId());
        var gateId = (UUID) gate.get("id");
        var answer = objectMapper.createObjectNode()
                .put("expected_gate_version", ((Number) gate.get("resource_version")).longValue())
                .put("request_id", UUID.randomUUID().toString());
        answer.putObject("answers").put("answer", "reuse the configuration");
        try (var pool = Executors.newSingleThreadExecutor()) {
            var pending = new TransactionTemplate(transactions).execute(transaction -> {
                jdbcTemplate.queryForObject("SELECT id FROM run_schedules WHERE id = ? FOR UPDATE", UUID.class, scheduleId);
                var answering = pool.submit(() -> mockMvc.perform(post("/api/gates/{gateId}/answer-clarification", gateId)
                                .header("Authorization", "Bearer " + token)
                                .contentType("application/json").content(answer.toString()))
                        .andExpect(status().isOk()));
                await().atMost(Duration.ofSeconds(10)).until(() -> Boolean.TRUE.equals(jdbcTemplate.queryForObject("""
                        SELECT EXISTS (SELECT 1 FROM pg_stat_activity
                            WHERE wait_event_type = 'Lock' AND query ILIKE '%run_schedules%')
                        """, Boolean.class)));
                assertEquals(runId, jdbcTemplate.queryForObject("SELECT id FROM runs WHERE id = ? FOR UPDATE NOWAIT",
                        UUID.class, runId));
                return answering;
            });
            pending.get(15, TimeUnit.SECONDS);
        }

        var answered = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertEquals(attempt.getId(), answered.attemptId());
        reset(acp);
        var processes = mock(AcpProcessLifecyclePort.class);
        var continuation = new OwnedAcpClarification(clarifications, queue, processes, acp);
        useAcpFixture(null, continuation);
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
            AcpRuntimePort.NodeTurnRequest request = call.getArgument(0);
            verify(processes).stop(eq(runId), anyString());
            assertEquals(AcpSessionOperation.LOAD_SESSION, request.sessionOperation());
            assertEquals("clarification-session", request.sessionId());
            assertEquals(2, request.clarificationTurn().turnNo());
            assertEquals("reuse the configuration", request.clarificationTurn().reply());
            return new AcpPreparedTurn("clarification-session", null, () ->
                    new AcpTurnResult("clarification-session", null, "end_turn", """
                            STEP_SUMMARY:
                            ```json
                            {"step_id":"build","attempt":1,"status":"success","actions":["reused configuration"]}
                            ```
                            """), () -> {});
        });
        doCallRealMethod().when(acp).prompt(any());
        var answeredRun = runRepository.findById(runId).orElseThrow();
        assertEquals(StepResult.ROUTED, aiNodes.continueOwned(answered, gateId, answeredRun, node, waitingAttempt));
        var finished = attempts.findByIdAndRunId(attempt.getId(), runId).orElseThrow();
        assertEquals("SUCCEEDED", finished.getStatus().name());
        assertEquals(waitingAttempt.getStartedAt(), finished.getStartedAt());
        assertEquals(waitingAttempt.getCheckpointRef(), finished.getCheckpointRef());
        assertEquals(waitingAttempt.getAgentSessionId(), finished.getAgentSessionId());
        assertTrue(finished.getClarificationActiveMillis() >= waitingAttempt.getClarificationActiveMillis());
        assertEquals("complete", runRepository.findById(runId).orElseThrow().getCurrentNodeId());
        assertEquals(1, count("node_executions"));
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE node_execution_id = ? AND event_type = 'agent_invocation_finished'
                """, Integer.class, finished.getId()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void ownedClarificationContinuesTheSameAttemptOnlyWithThePreparedSession(boolean losesCommitReply) throws Exception {
        flow = createOwnedAiFlow();
        var worker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(worker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var attempt = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(1).build();
        var checkpoint = checkpoints.preparePreAttemptCheckpoint(run, attempt);
        assertTrue(nodeTransactions.recordStart(queued, new NodeExecutionTxService.AttemptPlan(
                attempt.getId(), "ai", 1, checkpoint),
                new NodeExecutionTxService.SessionRef("exact-session", null, null, null)));
        var running = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var before = jdbcTemplate.queryForMap("""
                SELECT started_at, pre_attempt_sha, checkpoint_ref, agent_session_id, attempt_no
                FROM node_executions WHERE id = ?
                """, attempt.getId());
        var summary = objectMapper.readTree("""
                {"step_id":"build","attempt":1,"status":"needs_input","clarification":{"form":{
                  "kind":"human-form","version":"1","title":"Question",
                  "fields":[{"id":"answer","type":"text","label":"What should change?","required":true,"value":null}]
                }}}
                """);
        var gate = clarifications.openOwned(running, 1, summary).orElseThrow();
        assertTrue(clarifications.openOwned(running, 1, summary).isEmpty());
        assertEquals("WAITING_GATE", runRepository.findById(runId).orElseThrow().getStatus().name());
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var answer = clarifications.answer(gate.getId(), gate.getResourceVersion(), UUID.randomUUID(),
                objectMapper.readTree("{\"answer\":\"use the existing configuration\"}"), admin);
        assertEquals("QUEUED", answer.runStatus().name());
        var answered = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        var processes = mock(AcpProcessLifecyclePort.class);
        var acp = mock(AcpRuntimePort.class);
        var starter = new OwnedAcpClarification(clarifications, queue, processes, acp);
        var resumedRun = runRepository.findById(runId).orElseThrow();
        var node = objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class).getNodes().getFirst();
        java.util.function.Function<AiClarificationGateService.OwnedReply, AcpRuntimePort.NodeTurnRequest> request =
                reply -> new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(resumedRun), AcpRuntimeSnapshots.node(node), AcpRuntimeSnapshots.attempt(attempt), "qwen",
                        Path.of(run.getWorkspaceRoot()), null, null, null, null, run.getAiSessionMode(),
                        AcpSessionOperation.LOAD_SESSION, reply.sessionId(), null, "ai_clarification", List.of(),
                        List.of(), new AcpRuntimePort.TurnContinuation(
                        reply.answer().answeredTurnNo() + 1, 0, reply.answer().reply(), ignored -> {}));

        doThrow(new AcpRuntimeException("ACP_STOP_UNCONFIRMED", "Previous process still owns the slot"))
                .when(processes).stop(eq(runId), anyString());
        assertThrows(AcpRuntimeException.class, () -> starter.resume(answered, gate.getId(), request));
        verifyNoInteractions(acp);
        reset(processes);

        var discarded = new AtomicBoolean();
        when(acp.prepareNodeTurn(any())).thenAnswer(call -> {
            AcpRuntimePort.NodeTurnRequest preparedRequest = call.getArgument(0);
            assertEquals(AcpSessionOperation.LOAD_SESSION, preparedRequest.sessionOperation());
            assertEquals("exact-session", preparedRequest.sessionId());
            assertEquals("use the existing configuration", preparedRequest.clarificationTurn().reply());
            assertEquals(2, preparedRequest.clarificationTurn().turnNo());
            return new AcpPreparedTurn("wrong-session", null, () -> fail("Wrong ACP session reached prompt"),
                    () -> {}, () -> discarded.set(true));
        });
        assertTrue(starter.resume(answered, gate.getId(), request).isEmpty());
        assertTrue(discarded.get());
        assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
        verify(acp, never()).prompt(any());
        clearInvocations(acp, processes);

        doReturn(new AcpPreparedTurn("exact-session", null, () -> {
            assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
            return new AcpTurnResult("exact-session", null, "end_turn", "done");
        }, () -> {})).when(acp).prepareNodeTurn(any());
        doCallRealMethod().when(acp).prompt(any());
        if (losesCommitReply) {
            AiClarificationGateService tx = AopTestUtils.getUltimateTargetObject(clarifications);
            doAnswer(call -> {
                Object result = call.callRealMethod();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        throw new IllegalStateException("Lost clarification claim acknowledgement");
                    }
                });
                return result;
            }).when(tx).claimOwned(eq(answered), eq(gate.getId()), any(), eq("exact-session"));
        }
        var continued = starter.resume(answered, gate.getId(), request).orElseThrow();
        assertEquals(attempt.getId(), continued.work().attemptId());
        assertEquals("done", continued.result().text());
        assertTrue(starter.resume(answered, gate.getId(), request).isEmpty());
        var order = inOrder(processes, acp);
        order.verify(processes).stop(eq(runId), anyString());
        order.verify(acp).prepareNodeTurn(any());
        order.verify(acp).prompt(any());
        assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
        assertEquals(before, jdbcTemplate.queryForMap("""
                SELECT started_at, pre_attempt_sha, checkpoint_ref, agent_session_id, attempt_no
                FROM node_executions WHERE id = ?
                """, attempt.getId()));
        assertEquals(1, count("node_executions"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void manualRecoveryRestoresTheExactCrashedAttemptUnlessStopWins(boolean stopDuringRestore) throws Exception {
        flow = createOwnedAiFlow();
        var originalWorker = registerWorker("worker-1", "compatible", settingsRevision());
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        assertTrue(preparation.prepare(queue.findOwnedRun(originalWorker, runId).orElseThrow().fence()));
        var queued = queue.findOwnedRun(originalWorker, runId).orElseThrow().fence();
        var run = runRepository.findById(runId).orElseThrow();
        var initial = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(1).build();
        var checkpoint = checkpoints.preparePreAttemptCheckpoint(run, initial);
        assertTrue(nodeTransactions.recordStart(queued, new NodeExecutionTxService.AttemptPlan(
                initial.getId(), "ai", 1, checkpoint),
                new NodeExecutionTxService.SessionRef("isolated-before-crash", null, null, null)));
        Path readme = Path.of(run.getWorkspaceRoot()).resolve("main/README.md");
        Files.writeString(readme, "uncommitted edit from the interrupted attempt");

        var registration = registry.findByWorkerId(originalWorker.workerId()).orElseThrow().registration();
        var replacement = new Identity(originalWorker.workerId(), UUID.randomUUID());
        var session = new WorkerRegistrationSession(replacement, registration.endpoint(), registration.workspaceRoot(),
                registration.executionProfileKey(), registry, () -> 2, () -> true, () -> true);
        session.registerStarting();
        jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?",
                settingsRevision(), replacement.workerId());
        assertTrue(session.publishReady(settingsRevision(), startupRecovery::reconcileBeforeReady));
        var crashed = queue.findOwnedRun(replacement, runId).orElseThrow().fence();
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var activities = new RunActivityRegistry();
        if (stopDuringRestore) {
            doAnswer(call -> {
                mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                        .andExpect(status().isAccepted());
                return call.callRealMethod();
            }).when(revisitWorkspace).restoreCheckpoint(any(), any());
            assertFalse(crashRecovery.recover(crashed, admin, activities));
            assertEquals("STOPPING", runRepository.findById(runId).orElseThrow().getStatus().name());
            return;
        }

        assertTrue(crashRecovery.recover(crashed, admin, activities));
        assertEquals("# Runtime integration test", Files.readString(readme).trim());
        assertFalse(crashRecovery.recover(crashed, admin, activities));
        verify(revisitWorkspace).restoreCheckpoint(any(), any());
        var recovered = runRepository.findById(runId).orElseThrow();
        assertEquals("QUEUED", recovered.getStatus().name());
        assertEquals("build", recovered.getCurrentNodeId());
        assertEquals("CRASHED", jdbcTemplate.queryForObject(
                "SELECT status FROM node_executions WHERE id = ?", String.class, initial.getId()));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'run_crash_recovery_requested'
                """, Integer.class, runId));
        var second = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(queued.nodeId())
                .nodeKind("ai").attemptNo(2).build();
        var secondCheckpoint = checkpoints.preparePreAttemptCheckpoint(recovered, second);
        assertTrue(nodeTransactions.recordStart(queue.findOwnedRun(replacement, runId).orElseThrow().fence(),
                new NodeExecutionTxService.AttemptPlan(second.getId(), "ai", 2, secondCheckpoint),
                new NodeExecutionTxService.SessionRef("isolated-after-crash", null, null, null)));
        assertEquals("isolated-after-crash", jdbcTemplate.queryForObject(
                "SELECT agent_session_id FROM node_executions WHERE id = ?", String.class, second.getId()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @EnabledOnOs(OS.MAC)
    void nativeAcpPeerReceivesPromptOnlyAfterItsAttemptCommits(boolean stopDuringInitialize) throws Exception {
        settingsService.updateRuntimeCodingAgent("qwen", "test");
        flow = stopDuringInitialize ? createNativeAdjacentAiFlow() : createNativeMixedFlow();
        Path peer = tempDir.resolve("acp-commit-peer");
        String mode = stopDuringInitialize ? "initialize-held" : "prompt-ok";
        String launchCommand = AcpShellFixture.command(peer, mode, "e2e-default");
        if (!stopDuringInitialize) {
            // A real descendant writes its final contents only on TERM. The shell
            // checkpoint must include that last write, even though its AI attempt ended.
            launchCommand = """
                    if [[ ! -e "%s" ]]; then
                      : > "%s"
                      (trap 'printf before-shell > main/README.md; exit 0' TERM
                       while :; do /bin/sleep 0.1; done) &
                    fi
                    """.formatted(peer.resolve("writer-created"), peer.resolve("writer-created")) + launchCommand;
        }
        settingsService.updateRuntimeAgentLaunchCommand("qwen", launchCommand, "test");

        var worker = new Identity("worker-1", UUID.randomUUID());
        UUID instanceId = UUID.randomUUID();
        Path volume = Files.createDirectories(tempDir.resolve("worker-pvc").resolve(worker.workerId())).toRealPath();
        Files.writeString(volume.resolve(".hgsdlc-volume-id"), instanceId.toString());
        try (var lease = WorkerWorkspaceLease.acquire(volume, instanceId, worker.workerId())) {
            var tickets = new LaunchTicketStore(lease.launchDirectory(), instanceId, worker.workerId(), objectMapper);
            var processes = new WorkerRunProcesses(lease, instanceId, worker,
                    new ManagedProcessController(tickets, new MacOsProcessGroups(tickets)));
            var registration = new WorkerRegistrationSession(worker, URI.create("http://worker-1:8080/internal"),
                    volume.toString(), "compatible", registry, () -> 2, lease::isHeld, processes::previousWritersGone);
            registration.registerStarting();
            jdbcTemplate.update("UPDATE run_workers SET settings_applied_revision = ? WHERE worker_id = ?", settingsRevision(), worker.workerId());
            processes.recoverPreviousLaunches(Duration.ofSeconds(4));
            assertTrue(registration.publishReady(settingsRevision(), startupRecovery::reconcileBeforeReady));
            publishModelCatalog(worker, "qwen", "e2e-default");

            var launcher = new AcpProcessLauncher(acpProcessSettings, objectMapper, processes);
            var manager = new AcpProcessManager(acpProcessSettings, workspacePaths, new WorkerRunProcessStateService(runRepository), objectMapper,
                    event -> {}, launcher, Duration.ofSeconds(2));
            beans.autowireBean(manager);
            UUID runId = UUID.fromString(createdData(submit(Map.of("ai_session_mode", "shared_run_session"))).path("run_id").asText());
            try {
                if (stopDuringInitialize) {
                    assertStopDuringNativeInitialize(peer, worker, registration, processes, manager, runId);
                } else {
                    ReflectionTestUtils.setField(steps, "acpProcessLifecyclePort", manager);
                    ReflectionTestUtils.setField(aiNodes, "acpProcessLifecyclePort", manager);
                    ReflectionTestUtils.setField(stepTransitions, "acpProcessLifecyclePort", manager);
                    ReflectionTestUtils.setField(commandNodes, "acpProcesses", manager);
                    try {
                        assertNativePromptOrder(peer, worker, registration, processes, manager, runId);
                    } finally {
                        ReflectionTestUtils.setField(steps, "acpProcessLifecyclePort", acpProcesses);
                        ReflectionTestUtils.setField(aiNodes, "acpProcessLifecyclePort", acpProcesses);
                        ReflectionTestUtils.setField(stepTransitions, "acpProcessLifecyclePort", acpProcesses);
                        ReflectionTestUtils.setField(commandNodes, "acpProcesses", acpProcesses);
                    }
                }
            } finally {
                manager.stop(runId, "test finished");
                AcpShellFixture.cleanup(peer);
            }
            assertTrue(tickets.readAll().isEmpty());
        }
    }

    private void assertNativePromptOrder(Path peer, Identity worker, WorkerRegistrationSession registration,
            WorkerRunProcesses processes, AcpProcessManager manager, UUID runId) throws Exception {
        var created = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertTrue(preparation.prepare(created));
        var adapter = spy(new AcpRuntimeAdapter(manager, acpProcessSettings, objectMapper));
        doAnswer(call -> {
            List<String> methods = acpMethods(peer);
            assertTrue(List.of("session/new", "session/load").contains(methods.getLast()));
            assertEquals("RUNNING", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals("fixture-session", jdbcTemplate.queryForObject("""
                    SELECT agent_session_id FROM node_executions WHERE run_id = ? AND status = 'RUNNING'
                    """, String.class, runId));
            return call.callRealMethod();
        }).when(adapter).prompt(any());

        var starter = new OwnedAcpAttemptStart(adapter, nodeTransactions, preparation, checkpoints);
        var clarification = new OwnedAcpClarification(clarifications, queue, manager, adapter);
        useAcpFixture(starter, clarification);
        var executor = new ArrayDeque<Runnable>();
        List<UUID> completed = new java.util.ArrayList<>();
        var dispatcher = new OwnedRunDispatcher(worker, queue, registration::acceptsWork, executor::add, dispatch -> {
            var work = dispatch.fence();
            if ("verify".equals(work.nodeId())) {
                var current = runRepository.findById(runId).orElseThrow();
                var drift = assertThrows(AcpRuntimeException.class, () -> manager.ensureRunProcess(
                        AcpRuntimeSnapshots.run(current), "claude"));
                assertEquals("ACP_SECTION_CONFIGURATION_CHANGED", drift.getErrorCode());
            }
            if ("after-shell".equals(work.nodeId())) {
                assertEquals(0, manager.liveCount());
            }
            var outcome = steps.processOwnedTickStep(work);
            assertTrue(List.of(ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome.ADVANCED,
                    ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome.PAUSED).contains(outcome));
            if (!"review".equals(work.nodeId())) {
                completed.add(jdbcTemplate.queryForObject("""
                    SELECT id FROM node_executions WHERE run_id = ? AND node_id = ? AND status = 'SUCCEEDED'
                    """, UUID.class, runId, work.nodeId()));
            }
            return outcome;
        }, stopped -> fail("Run was not stopped"), processes.activities(),
                (previous, next) -> steps.canContinueOwnedTick(next), () -> processes.beginTask(Duration.ofSeconds(10)),
                null, () -> 1);

        dispatcher.wake(runId);
        assertEquals(1, executor.size());
        executor.removeFirst().run();
        assertEquals(4, completed.size());
        assertEquals(4, completed.stream().distinct().count());
        assertEquals(3, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM audit_events WHERE run_id = ? AND event_type = 'agent_invocation_finished'
                """, Integer.class, runId));
        String requests = Files.readString(peer.resolve("requests.jsonl"));
        assertTrue(requests.contains("Prepare the change."));
        assertTrue(requests.contains("Verify the change."));
        assertTrue(executor.isEmpty());
        var waiting = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.WAITING_GATE, waiting.getStatus());
        assertEquals(0, manager.liveCount());
        var shellCheckpoint = jdbcTemplate.queryForObject("""
                SELECT pre_attempt_sha FROM node_executions WHERE run_id = ? AND node_id = 'shell'
                """, String.class, runId);
        Path repo = Path.of(waiting.getWorkspaceRoot()).resolve("main");
        assertEquals("before-shell", runFixtureCommand(repo, "git", "show", shellCheckpoint + ":README.md"));
        assertEquals("after-shell", Files.readString(repo.resolve("README.md")));
        assertEquals(List.of("initialize", "session/new", "qwen/status/session/tasks", "session/prompt",
                "qwen/status/session/tasks", "session/load", "qwen/status/session/tasks", "session/prompt",
                "qwen/status/session/tasks", "initialize", "session/load", "qwen/status/session/tasks", "session/prompt",
                "qwen/status/session/tasks"), acpMethods(peer));
    }

    private void assertStopDuringNativeInitialize(Path peer, Identity worker, WorkerRegistrationSession registration,
            WorkerRunProcesses processes, AcpProcessManager manager, UUID runId) throws Exception {
        var created = queue.findOwnedRun(worker, runId).orElseThrow().fence();
        assertTrue(preparation.prepare(created));
        var adapter = new AcpRuntimeAdapter(manager, acpProcessSettings, objectMapper);
        var starter = new OwnedAcpAttemptStart(adapter, nodeTransactions, preparation, checkpoints);
        var clarification = new OwnedAcpClarification(clarifications, queue, manager, adapter);
        useAcpFixture(starter, clarification);
        var stopHandler = new OwnedRunStopHandler(Runnable::run, processes, manager, stopFinalizer, Duration.ofSeconds(5));
        var dispatcher = new OwnedRunDispatcher(worker, queue, registration::acceptsWork, Runnable::run,
                dispatch -> assertEquals(Outcome.UNCHANGED, steps.processOwnedTickStep(dispatch.fence())),
                stopHandler, processes.activities(), (previous, next) -> steps.canContinueOwnedTick(next));
        try (var concurrent = Executors.newSingleThreadExecutor()) {
            var initializing = concurrent.submit(() -> dispatcher.wake(runId));
            await().atMost(Duration.ofSeconds(5)).until(() -> Files.isRegularFile(peer.resolve("requests.jsonl"))
                    && acpMethods(peer).contains("initialize"));
            assertEquals("QUEUED", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals(0, count("node_executions"));

            mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + token))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("stopping"));
            dispatcher.wake(runId);
            initializing.get(7, TimeUnit.SECONDS);
            assertEquals("CANCELLED", runRepository.findById(runId).orElseThrow().getStatus().name());
            assertEquals(0, count("node_executions"));
            assertEquals(List.of("initialize"), acpMethods(peer));
            AcpShellFixture.assertStopped(peer);
        }
    }

    private String createNativeAdjacentAiFlow() throws Exception {
        return createPublishedFlow("native-adjacent-ai", """
                id: native-adjacent-ai
                version: "1.0"
                canonical_name: native-adjacent-ai@1.0
                title: Native adjacent AI nodes
                coding_agent: qwen
                status: published
                start_node_id: build
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: verify}
                    on_failure: {transition: complete}
                  - id: verify
                    title: Verify
                    type: ai
                    routing_type: static
                    instruction: Verify the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: complete}
                    on_failure: {transition: complete}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "build", "qwen").getCanonicalName();
    }

    private String createNativeMixedFlow() throws Exception {
        return createPublishedFlow("native-mixed-tick", """
                id: native-mixed-tick
                version: "1.0"
                canonical_name: native-mixed-tick@1.0
                title: Native mixed tick
                coding_agent: qwen
                status: published
                start_node_id: build
                failure_node_id: complete
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: verify}
                    on_failure: {transition: complete}
                  - id: verify
                    title: Verify
                    type: ai
                    routing_type: static
                    instruction: Verify the change.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: shell}
                    on_failure: {transition: complete}
                  - id: shell
                    title: Shell
                    type: command
                    instruction: test "$(cat README.md)" = before-shell && printf after-shell > README.md
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: after-shell}
                  - id: after-shell
                    title: Continue
                    type: ai
                    routing_type: static
                    instruction: Confirm shell finished.
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success: {transition: review}
                    on_failure: {transition: complete}
                  - id: review
                    title: Review
                    type: human_approval
                    assignee: TEAM_MEMBER
                    reviewers: [QA]
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve: {transition: complete}
                    on_rework: {transition: build}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "build", "qwen").getCanonicalName();
    }

    private List<String> acpMethods(Path peer) throws Exception {
        List<String> methods = new java.util.ArrayList<>();
        for (String line : Files.readAllLines(peer.resolve("requests.jsonl"))) {
            methods.add(objectMapper.readTree(line).path("method").asText());
        }
        return methods;
    }

    private String createOwnedAiFlow() throws Exception {
        return createPublishedFlow("owned-ai-start", """
                id: owned-ai-start
                version: "1.0"
                canonical_name: owned-ai-start@1.0
                title: Owned AI start
                status: published
                start_node_id: build
                failure_node_id: complete
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    clarification: {enabled: true}
                    retry_policy: {attempts: 1, on_errors: [TRANSIENT_AGENT_ERROR]}
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "build").getCanonicalName();
    }

    enum StartOutcome {
        COMMITTED, COMMIT_ACK_LOST, ROLLED_BACK, STOPPED, STOPPED_AFTER_PROMPT, REPLACED_AFTER_PROMPT,
        COMPLETION_ROLLED_BACK, FAILED_WITH_ROUTE, FAILED_WITH_LIVE_WRITERS
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void isolatedSessionsMayChangeMcpWhileSharedSessionsRequireCompatibleServers(boolean compatible) throws Exception {
        mcpSettings.create(projectId, new CreateMcpServerSettingCommand("local-fixture", "test tools", true,
                objectMapper.readTree("""
                        {"connection":{"type":"LOCAL_COMMAND","command":"echo"}}
                        """)), userRepository.findByUsername("admin").orElseThrow());
        registerWorker("worker-1", "compatible", settingsRevision());

        flow = createPublishedFlow("adjacent-ai", """
                id: adjacent-ai
                version: "1.0"
                canonical_name: adjacent-ai@1.0
                title: Adjacent AI nodes
                status: published
                start_node_id: build
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    mcp_refs: [local-fixture]
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: check
                    on_failure:
                      transition: complete
                  - id: check
                    title: Check
                    type: ai
                    routing_type: static
                    instruction: Check the change.
                    mcp_refs: %s
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(compatible ? "[local-fixture]" : "[]"), "build").getCanonicalName();
        if (!compatible) {
            var result = submit(Map.of("ai_session_mode", "shared_run_session"))
                    .andExpect(status().isBadRequest()).andReturn().getResponse();
            String message = objectMapper.readTree(result.getContentAsString()).path("error").path("message").asText();
            assertTrue(message.contains("build") && message.contains("check") && message.contains("MCP"));
            assertEmptyAdmission();
        }
        var mode = compatible ? "shared_run_session" : "isolated_attempt_sessions";
        UUID runId = UUID.fromString(createdData(submit(Map.of("ai_session_mode", mode))).path("run_id").asText());
        var bindings = objectMapper.readTree(runRepository.findById(runId).orElseThrow().getMcpSnapshotJson()).path("node_bindings");
        assertEquals("local-fixture", bindings.at("/build/resolved_refs/0").asText());
        assertEquals(compatible ? 1 : 0, bindings.at("/check/resolved_refs").size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableMcpRefRejectsAdmissionWithoutRunOrWorkspace(boolean disabled) throws Exception {
        String ref = "unavailable-fixture";
        String code = disabled ? "MCP_REF_DISABLED" : "MCP_REF_NOT_FOUND";
        var admin = userRepository.findByUsername("admin").orElseThrow();
        var config = objectMapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"echo"}}
                """);
        var unavailable = disabled ? mcpSettings.create(projectId,
                new CreateMcpServerSettingCommand(ref, "test tools", false, config), admin) : null;
        registerWorker("worker-1", "compatible", settingsRevision());
        flow = createPublishedFlow("unavailable-mcp", """
                id: unavailable-mcp
                version: "1.0"
                canonical_name: unavailable-mcp@1.0
                title: Unavailable MCP
                status: published
                start_node_id: build
                nodes:
                  - id: build
                    title: Build
                    type: ai
                    routing_type: static
                    instruction: Prepare the change.
                    mcp_refs: [unavailable-fixture]
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete
                    on_failure:
                      transition: complete
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """, "build").getCanonicalName();
        clearInvocations(workspace, bootstrap);

        mockMvc.perform(post("/api/runs/mcp-preflight")
                        .header("Authorization", "Bearer " + token)
                        .contentType("application/json")
                        .content(objectMapper.writeValueAsBytes(Map.of("project_id", projectId, "flow_canonical_name", flow))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].node_id").value("build"))
                .andExpect(jsonPath("$.data[0].mcp_ref").value(ref))
                .andExpect(jsonPath("$.data[0].code").value(code));
        var response = submit().andExpect(status().isBadRequest()).andReturn().getResponse();
        assertEquals("MCP ref '" + ref + "' unavailable for project: " + code,
                objectMapper.readTree(response.getContentAsString()).path("error").path("message").asText());
        assertEmptyAdmission();
        assertEquals(0, count("node_executions"));
        assertEquals(0, count("audit_events"));
        assertFalse(Files.exists(tempDir.resolve("worker-pvc")));
        verifyNoInteractions(workspace, bootstrap);

        if (unavailable == null) {
            mcpSettings.create(projectId, new CreateMcpServerSettingCommand(ref, "test tools", true, config), admin);
        } else {
            mcpSettings.setEnabled(projectId, unavailable.id(), true, unavailable.resourceVersion(), admin);
        }
        UUID runId = UUID.fromString(createdData(submit()).path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        assertEquals(RunStatus.CREATED, run.getStatus());
        assertEquals(1, count("run_repositories"));
        assertEquals(1L, auditEventRepository.countByRunId(runId));
        var snapshot = objectMapper.readTree(run.getMcpSnapshotJson());
        assertEquals("echo", snapshot.path("settings").path(ref).at("/config/connection/command").asText());
        var binding = snapshot.path("node_bindings").path("build");
        assertEquals(objectMapper.valueToTree(List.of(ref)), binding.path("requested_refs"));
        assertEquals(objectMapper.valueToTree(List.of(ref)), binding.path("resolved_refs"));
        assertTrue(binding.path("skipped_refs").isArray() && binding.path("skipped_refs").isEmpty());
        assertTrue(snapshot.path("warnings").isArray() && snapshot.path("warnings").isEmpty());
    }

    private byte[] officeFile(Map<String, String> entries) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private Map<String, String> attachment(String name, byte[] bytes) {
        return Map.of("name", name, "content_base64", Base64.getEncoder().encodeToString(bytes));
    }

    private void rewriteBranch(Path remote) throws Exception {
        var tree = runFixtureCommand(remote, "git", "rev-parse", "refs/heads/main^{tree}");
        var replacement = runFixtureCommand(remote, "git", "-c", "user.name=Runtime test",
                "-c", "user.email=runtime-test@example.com", "commit-tree", tree, "-m", "Unrelated upstream revision");
        runFixtureCommand(remote, "git", "update-ref", "refs/heads/main", replacement);
        assertEquals(replacement, runFixtureCommand(remote, "git", "rev-parse", "refs/heads/main"));
    }

    private JsonNode systemLaunchData(ResultActions response) throws Exception {
        var result = response.andExpect(status().isCreated()).andReturn();
        var data = objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
        assertEquals(1, data.size());
        assertTrue(data.path("run_id").isTextual());
        return data;
    }

    private JsonNode createdData(ResultActions response) throws Exception {
        String body = response.andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("created"))
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data");
    }

    private Integer receiptStatus() {
        return jdbcTemplate.queryForObject(
                "SELECT response_status FROM idempotency_keys WHERE idempotency_key = ?", Integer.class, key);
    }

    private UUID receiptActor() {
        return jdbcTemplate.queryForObject(
                "SELECT actor_user_id FROM idempotency_keys WHERE idempotency_key = ?", UUID.class, key);
    }

    private ResultActions submit() throws Exception {
        return submit(Map.of());
    }

    private ResultActions submit(Map<String, Object> options) throws Exception {
        return submit(options, key);
    }

    private ResultActions submit(Map<String, Object> options, String requestKey) throws Exception {
        var body = new LinkedHashMap<String, Object>(Map.of(
                "project_id", projectId,
                "flow_canonical_name", flow,
                "feature_request", "prepare on assigned worker",
                "publish_mode", "local",
                "ai_session_mode", "isolated_attempt_sessions",
                "user_files", List.of(
                        Map.of("name", "first.txt", "content_base64", Base64.getEncoder().encodeToString(original)),
                        Map.of("name", "second.txt", "content_base64", "c2Vjb25k")
                )));
        body.putAll(options);
        return mockMvc.perform(post("/api/runs")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", requestKey)
                .contentType("application/json")
                .content(objectMapper.writeValueAsBytes(body)));
    }

    private Identity registerWorker(String id, String profile, long revision) {
        var identity = new Identity(id, UUID.randomUUID());
        assertTrue(registry.insertStarting(new Registration(identity, URI.create("http://" + id + ":8080/internal"),
                tempDir.resolve("worker-pvc").resolve(id).toString(), profile, 2)));
        assertTrue(registry.recordSettingsApplied(identity, revision, 2));
        assertTrue(registry.markReady(identity, revision));
        if ("compatible".equals(profile) && revision == settingsRevision()) {
            publishModelCatalog(identity, "codex", "stub-acp-model");
        }
        return identity;
    }

    private long settingsRevision() {
        return placementRequirements.current().settingsRevision();
    }

    private void publishModelCatalog(Identity worker, String agent, String model) {
        var selection = modelSelection.forAgent(agent);
        var heartbeatTimeout = placementRequirements.current().heartbeatTimeout();
        var lookup = modelCatalog.readOrRequest(selection);
        if (lookup.snapshot().isEmpty()) {
            var claim = modelCatalog.claim(selection, worker, heartbeatTimeout, lookup.checkId().orElseThrow()).orElseThrow();
            assertTrue(modelCatalog.finish(claim, WorkerModelCatalogStore.Outcome.PUBLISH,
                    List.of(new AcpModelInfo(model, model, "Integration test runtime model")), heartbeatTimeout));
        }
        var snapshot = modelCatalog.read(selection).orElseThrow();
        assertEquals(selection.settingsRevision(), snapshot.settingsRevision());
        assertEquals(selection.executionProfileKey(), snapshot.executionProfileKey());
        assertEquals(List.of(model), snapshot.models().stream().map(AcpModelInfo::modelId).toList());
    }

    private void assertEmptyAdmission() {
        assertEquals(0, count("runs"));
        assertEquals(0, count("run_repositories"));
        assertEquals(0, count("run_input_files"));
        assertEquals(0, count("idempotency_keys"));
        verifyNoInteractions(workerTransport);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
