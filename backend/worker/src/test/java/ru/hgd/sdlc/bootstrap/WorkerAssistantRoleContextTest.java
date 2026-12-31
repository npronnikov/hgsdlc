package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.actuate.beans.BeansEndpoint;
import org.springframework.boot.actuate.web.mappings.servlet.DispatcherServletsMappingDescriptionProvider;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.data.repository.core.support.RepositoryFactoryInformation;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerMcpDiagnosticsController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerModelCatalogRequest;
import ru.hgd.sdlc.adapters.internal.worker.WorkerTakeoverController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpDeferredCleanup;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.port.out.AssistantSessionSettings;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.WorkerAssistantSessionSettings;
import ru.hgd.sdlc.application.execution.HumanTakeoverTxService;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelQueries;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AiNodeExecutionSettings;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.RunEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.CodingAgentCheckService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.SharedWorkerModelCatalog;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.application.settings.ExecutionSettingsSnapshotReader;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerAssistantRoleContextTest {
    @TempDir
    Path workspace;

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void startsTheWorkerCompositionWithPersistentConversationsAndTheAcpAdapter(boolean schedulerEnabled) throws Exception {
        var lease = mock(WorkerWorkspaceLease.class);
        var processes = mock(WorkerRunProcesses.class);
        when(lease.verifyMountedVolume()).thenReturn(true);
        when(processes.identity()).thenReturn(new Identity("assistant-worker", UUID.randomUUID()));
        when(processes.previousWritersGone()).thenReturn(true);
        when(processes.activities()).thenReturn(new RunActivityRegistry());
        var resources = new WorkerProcessConfiguration.WorkerProcessResources(workspace, lease, processes);

        var profile = java.nio.file.Files.writeString(workspace.resolve("profile.yaml"),
                "codex:\n  connection: {baseUrl: https://gateway.invalid/v1, apiKeyFile: test-key, defaultModel: test}\n");
        java.nio.file.Files.writeString(workspace.resolve("test-key"), java.util.UUID.randomUUID().toString());
        try (var context = RoleApplication.builder(WorkerApplication.class, ApplicationRole.WORKER)
                .initializers(ctx -> ctx.addBeanFactoryPostProcessor(beans -> {
                    var definition = (AbstractBeanDefinition) beans.getBeanDefinition("workerProcessResources");
                    definition.setInstanceSupplier(() -> resources);
                }))
                .run("--HGSDLC_AGENT_PROFILE_FILE=" + profile, "--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=jdbc:h2:mem:assistant_worker;MODE=PostgreSQL",
                        "--spring.datasource.username=sa", "--spring.jpa.hibernate.ddl-auto=validate",
                        "--spring.config.import=classpath:scm-defaults.properties",
                        "--hgsdlc.application.role=worker", "--hgsdlc.worker.endpoint=http://127.0.0.1:8080",
                        "--hgsdlc.scheduler.enabled=" + schedulerEnabled,
                        "--hgsdlc.worker.local-wake-enabled=" + !schedulerEnabled,
                        "--hgsdlc.worker.local-control-enabled=" + !schedulerEnabled,
                        "--server.forward-headers-strategy=none",
                        "--hgsdlc.worker.execution-profile-key=assistant-test", "--app.version=99.1.0",
                        "--runtime.external-gate.secret-store-encryption-key="
                                + Base64.getEncoder().encodeToString(new byte[32]))) {
            assertThat(context.getBean(AssistantTurnHistory.class)).isInstanceOf(AssistantChatService.class);
            assertThat(context.getBean(AssistantAcpPort.class)).isInstanceOf(AssistantAcpAdapter.class);
            assertThat(context.getBeansOfType(AssistantSessionSettings.class).values())
                    .singleElement().isInstanceOf(WorkerAssistantSessionSettings.class);
            assertThat(context.getBeansOfType(CodingAgentModelCatalogPort.class).values())
                    .singleElement().isInstanceOf(SharedWorkerModelCatalog.class);
            assertThat(context.getBeansOfType(WorkerModelCatalogRefresh.class).values())
                    .singleElement().isInstanceOf(WorkerModelDiscovery.class);
            assertThat(context.getBeansOfType(WorkerModelCatalogStore.class)).containsOnlyKeys("workerModelCatalogStore");
            assertThat(context.getBeansOfType(RuntimeModelSelection.class)).hasSize(1);
            assertThat(context.getBeansOfType(CodingAgentCheckService.class)).hasSize(1);
            assertThat(context.getBeansOfType(CodingAgentCheckQueries.class)).containsOnlyKeys("codingAgentCheckService");
            assertThat(context.getBeansOfType(CodingAgentModelQueries.class)).hasSize(1);
            assertThat(context.getBeansOfType(CodingAgentModelCatalogCommands.class)).containsOnlyKeys("codingAgentModelCatalogCommands");
            assertThat(context.getBean(WorkerAssistantConversationController.class)).isNotNull();
            assertThat(context.getBean(WorkerWorkspaceCleanupExecutor.class)).isNotNull();
            assertThat(context.getBean(WorkerDebugContinuationController.class)).isNotNull();
            assertThat(context.getBean(WorkerGateConversationController.class)).isNotNull();
            assertThat(context.getBean(WorkerMcpDiagnosticsController.class)).isNotNull();
            assertThat(context.getBean(GateAskService.class)).isNotNull();
            var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            assertThat(mappings.getHandlerMethods().entrySet())
                    .filteredOn(mapping -> mapping.getValue().getBeanType() == WorkerModelCatalogController.class)
                    .singleElement().satisfies(mapping -> {
                        assertThat(mapping.getKey().getPatternValues()).containsExactly(WorkerModelCatalogRequest.PATH);
                        assertThat(mapping.getKey().getMethodsCondition().getMethods()).containsExactly(RequestMethod.POST);
                    });
            assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                    handler.getBeanType().getSimpleName().equals("WorkerCatalogPublicationController"));
            assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                    handler.getBeanType().getSimpleName().equals("WorkerCatalogRepairController"));
            assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                    handler.getBeanType().getPackageName().startsWith("ru.hgd.sdlc.adapters.rest."));
            assertThat(context.getBean(JobRegistry.class).registrations())
                    .extracting(registration -> registration.job().name())
                    .containsExactlyInAnyOrder("workspace-cleanup-queue", "server-metric-sample",
                            "worker-heartbeat", "worker-run-queue",
                            "acp-deferred-cleanup", "mcp-diagnostic-cleanup");
            assertThat(context.getBeansOfType(WorkerRuntimeLifecycle.class)).hasSize(1);
            assertThat(context.getBeansOfType(WorkerRegistrationSession.class)).hasSize(1);
            assertThat(context.getBean(WorkerRegistrationSession.class).acceptsWork()).isTrue();
            assertThat(context.getBeansOfType(AcpProcessSettings.class)).hasSize(1);
            assertThat(context.getBeansOfType(AiNodeExecutionSettings.class)).hasSize(1);
            assertThat(context.getBeansOfType(RunGitIdentitySettings.class)).hasSize(1);
            assertThat(context.getBeansOfType(WorkspaceRootProvider.class)).hasSize(1);
            assertThat(context.getBeansOfType(ExecutionSettingsSnapshotReader.class)).hasSize(1);
            assertThat(context.getBeansOfType(RuntimeStartupAdmission.class)).hasSize(1);
            assertThat(context.getBean(RuntimeStartupAdmission.class).isReady()).isTrue();
            assertThat(context.getBeansOfType(DataSource.class)).containsOnlyKeys("dataSource");
            assertThat(context.getBeansOfType(EntityManagerFactory.class)).containsOnlyKeys("entityManagerFactory");
            var entities = context.getBean(EntityManagerFactory.class).getMetamodel().getEntities();
            assertThat(entities).hasSize(51);
            assertThat(context.getBeansOfType(PlatformTransactionManager.class)).containsOnlyKeys("transactionManager");
            assertThat(context.getBeansOfType(RepositoryFactoryInformation.class).values()).hasSize(50)
                    .extracting(factory -> factory.getRepositoryInformation().getRepositoryInterface())
                    .doesNotHaveDuplicates();
            assertThat(context.getBeansOfType(RunEventPublisher.class)).hasSize(1);
            assertThat(context.getBeansOfType(AssistantEventPublisher.class)).hasSize(1);
            assertThat(context.getClassLoader().getResource("ru/hgd/sdlc/scheduler/SchedulerEngine.class")).isNull();
            assertThat(context.getClassLoader().getResource("ru/hgd/sdlc/eventstream/PostgresNotificationReceiver.class"))
                    .isNull();
            assertThat(context.getClassLoader().getResource("ru/hgd/sdlc/bootstrap/ApiApplication.class")).isNull();
            if (schedulerEnabled) {
                assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).hasSize(1);
                assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                        .extracting(ScheduledJobHandler::job)
                        .containsExactlyInAnyOrder(SchedulerJobName.PR_QUEUE, SchedulerJobName.BENCHMARK_DISPATCH,
                                SchedulerJobName.BENCHMARK_EVIDENCE, SchedulerJobName.BENCHMARK_JUDGE,
                                SchedulerJobName.WORKER_EXTERNAL_GATE_POLL);
                assertThat(context.getBeansOfType(SecurityFilterChain.class).keySet())
                        .containsExactlyInAnyOrder("securityFilterChain", "schedulerPrivateSecurity");
                assertThat(context.containsBean("workerDrainRoute")).isFalse();
            } else {
                assertThat(context.getBeansOfType(WorkerSchedulerReceiver.class)).isEmpty();
                assertThat(context.getBeansOfType(ScheduledJobHandler.class)).isEmpty();
                assertThat(context.getBeansOfType(SecurityFilterChain.class).keySet()).containsExactlyInAnyOrder(
                        "securityFilterChain", "localWorkerWakeSecurity", "workerDrainSecurity");
                assertThat(context.containsBean("workerDrainRoute")).isTrue();
            }
            assertThat(context.getBeansOfType(AcpProcessManager.class)).hasSize(1);
            assertThat(context.getBeansOfType(AcpDeferredCleanup.class)).hasSize(1);
            assertThat(context.getBean(WorkerTakeoverController.class)).isNotNull();
            assertThat(context.getBean(HumanTakeoverTxService.class)).isNotNull();

            var jdbc = context.getBean(JdbcTemplate.class);
            jdbc.update("""
                    MERGE INTO system_settings (setting_key, setting_value, updated_at) KEY (setting_key)
                    VALUES (?, ?, CURRENT_TIMESTAMP)
                    """, WorkerExecutionSettings.WORKSPACE_ROOT_KEY, workspace.resolve("different-settings-root").toString());
            assertThat(context.getBean(WorkspaceRootProvider.class).getWorkspaceRoot()).isEqualTo(workspace.toString());
            var queue = context.getBean(WorkspaceCleanupQueue.class);
            String owner = processes.identity().workerId();
            UUID conversationId = UUID.randomUUID();
            UUID runId = UUID.randomUUID();
            for (var entry : java.util.Map.of(Kind.ASSISTANT_CONVERSATION, conversationId, Kind.RUN, runId).entrySet()) {
                jdbc.update("""
                        INSERT INTO workspace_cleanup_jobs (worker_id, target_kind, target_key, path)
                        VALUES (?, ?, ?, ?)
                        """, owner, entry.getKey().name(), entry.getValue().toString(), workspace.resolve(entry.getValue().toString()).toString());
            }
            var pending = queue.pending(owner, null, 32);
            assertThat(pending).extracting(WorkspaceCleanupQueue.Job::kind)
                    .containsExactlyInAnyOrder(Kind.ASSISTANT_CONVERSATION, Kind.RUN);
            assertThat(queue.pending(owner, pending.getLast(), 32)).isEmpty();

            var webContext = (ServletWebServerApplicationContext) context;
            assertWakeAndControlRoutes(webContext, schedulerEnabled);
            if ("true".equals(System.getenv("HGSDLC_TEST_COMPOSITION_INVENTORY"))) {
                var mapper = context.getBean(ObjectMapper.class);
                var mode = "worker-h2,scheduler=" + schedulerEnabled;
                System.out.println("COMPOSITION " + mode + " BEANS "
                        + mapper.writeValueAsString(new BeansEndpoint(context).beans()));
                System.out.println("COMPOSITION " + mode + " ROUTES "
                        + mapper.writeValueAsString(new DispatcherServletsMappingDescriptionProvider().describeMappings(context)));
                System.out.println("COMPOSITION " + mode + " ENTITIES "
                        + mapper.writeValueAsString(entities.stream().map(entity -> entity.getJavaType().getName()).sorted().toList()));
            }
        }
    }

    private static void assertWakeAndControlRoutes(ServletWebServerApplicationContext context, boolean schedulerEnabled)
            throws Exception {
        String base = "http://127.0.0.1:" + context.getWebServer().getPort();
        var wake = HttpRequest.newBuilder(URI.create(base + "/internal/worker/runs/" + UUID.randomUUID() + "/wake"))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-HGSDLC-Worker-Protocol-Version", "1")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"worker_id":"assistant-worker","incarnation_id":"%s"}
                        """.formatted(UUID.randomUUID()))).build();
        var invalidDrainVersion = HttpRequest.newBuilder(URI.create(base + "/internal/worker/control/drain"))
                .timeout(Duration.ofSeconds(5))
                .header("X-HGSDLC-Worker-Protocol-Version", "2")
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        try (var client = HttpClient.newHttpClient()) {
            var wakeResponse = client.send(wake, HttpResponse.BodyHandlers.ofString());
            var drainResponse = client.send(invalidDrainVersion, HttpResponse.BodyHandlers.ofString());
            if (schedulerEnabled) {
                assertThat(wakeResponse.statusCode()).isEqualTo(401);
                assertThat(drainResponse.statusCode()).isEqualTo(401);
                assertThat(wakeResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).isEmpty();
                assertThat(drainResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).isEmpty();
            } else {
                // Both loopback chains apply on their own route; the wake still rejects a foreign incarnation.
                assertThat(wakeResponse.statusCode()).isEqualTo(409);
                assertThat(drainResponse.statusCode()).isEqualTo(400);
                assertThat(wakeResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
                assertThat(drainResponse.headers().firstValue("X-HGSDLC-Worker-Protocol-Version")).contains("1");
                assertThat(context.getBean(ObjectMapper.class).readTree(drainResponse.body()).at("/error/code").asText())
                        .isEqualTo("UNSUPPORTED_WORKER_PROTOCOL_VERSION");
            }
        }
    }
}
