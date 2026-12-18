package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.AbstractBeanDefinition;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerDebugContinuationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerTakeoverController;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessSweeper;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceLease;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.execution.HumanTakeoverTxService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.service.GateAskService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerReceiver;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;

import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkerAssistantRoleContextTest {
    @TempDir
    Path workspace;

    @Test
    void startsTheWorkerCompositionWithPersistentConversationsAndTheAcpAdapter() {
        var lease = mock(WorkerWorkspaceLease.class);
        var processes = mock(WorkerRunProcesses.class);
        when(lease.verifyMountedVolume()).thenReturn(true);
        when(processes.identity()).thenReturn(new Identity("assistant-worker", UUID.randomUUID()));
        when(processes.previousWritersGone()).thenReturn(true);
        when(processes.activities()).thenReturn(new RunActivityRegistry());
        var resources = new WorkerProcessConfiguration.WorkerProcessResources(workspace, lease, processes);

        try (var context = new SpringApplicationBuilder(WorkerApplication.class)
                .initializers(ctx -> ctx.addBeanFactoryPostProcessor(beans -> {
                    var definition = (AbstractBeanDefinition) beans.getBeanDefinition("workerProcessResources");
                    definition.setInstanceSupplier(() -> resources);
                }))
                .run("--server.address=127.0.0.1", "--server.port=0",
                        "--spring.datasource.url=jdbc:h2:mem:assistant_worker;MODE=PostgreSQL",
                        "--spring.datasource.username=sa", "--spring.jpa.hibernate.ddl-auto=validate",
                        "--spring.config.import=classpath:scm-defaults.properties",
                        "--hgsdlc.application.role=worker", "--hgsdlc.worker.endpoint=http://127.0.0.1:8080",
                        "--hgsdlc.scheduler.enabled=true",
                        "--hgsdlc.worker.execution-profile-key=assistant-test", "--app.version=99.1.0",
                        "--runtime.external-gate.secret-store-encryption-key="
                                + Base64.getEncoder().encodeToString(new byte[32]))) {
            assertThat(context.getBean(AssistantTurnHistory.class)).isInstanceOf(AssistantChatService.class);
            assertThat(context.getBean(AssistantAcpPort.class)).isInstanceOf(AssistantAcpAdapter.class);
            assertThat(context.getBean(WorkerAssistantConversationController.class)).isNotNull();
            assertThat(context.getBean(WorkerWorkspaceCleanupExecutor.class)).isNotNull();
            assertThat(context.getBean(WorkerDebugContinuationController.class)).isNotNull();
            assertThat(context.getBean(WorkerGateConversationController.class)).isNotNull();
            assertThat(context.getBean(GateAskService.class)).isNotNull();
            var mappings = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                    handler.getBeanType().getSimpleName().equals("WorkerCatalogPublicationController"));
            assertThat(mappings.getHandlerMethods().values()).noneMatch(handler ->
                    handler.getBeanType().getSimpleName().equals("WorkerCatalogRepairController"));
            assertThat(context.getBean(JobRegistry.class).registrations())
                    .extracting(registration -> registration.job().name())
                    .containsExactlyInAnyOrder("workspace-cleanup-queue", "server-metric-sample",
                            "worker-heartbeat", "worker-run-queue", "acp-process-sweep",
                            "acp-deferred-cleanup", "assistant-acp-session-sweep");
            assertThat(context.getBean(WorkerSchedulerReceiver.class)).isNotNull();
            assertThat(context.getBeansOfType(ScheduledJobHandler.class).values())
                    .extracting(ScheduledJobHandler::job)
                    .containsExactlyInAnyOrder(SchedulerJobName.PR_QUEUE, SchedulerJobName.BENCHMARK_DISPATCH,
                            SchedulerJobName.BENCHMARK_EVIDENCE, SchedulerJobName.BENCHMARK_JUDGE,
                            SchedulerJobName.WORKER_EXTERNAL_GATE_POLL);
            assertThat(context.getBeansOfType(AcpProcessManager.class)).hasSize(1);
            assertThat(context.getBeansOfType(AcpProcessSweeper.class)).hasSize(1);
            assertThat(context.getBean(WorkerTakeoverController.class)).isNotNull();
            assertThat(context.getBean(HumanTakeoverTxService.class)).isNotNull();

            var jdbc = context.getBean(JdbcTemplate.class);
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
        }
    }
}
