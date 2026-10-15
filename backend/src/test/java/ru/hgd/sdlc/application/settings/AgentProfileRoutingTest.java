package ru.hgd.sdlc.application.settings;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.adapters.plugin.agent.usage.CodexTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.agent.usage.FallbackTokenUsageParser;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.TokenUsageCaptureService;
import ru.hgd.sdlc.application.execution.TokenUsageTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.NodeLogService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

class AgentProfileRoutingTest {
    @TempDir Path workspace;

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(CodingAgentCatalogProperties.class, AgentTemplateLoader.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withPropertyValues("runtime.agent-descriptors.custom.default=true",
                        "runtime.agent-descriptors.custom.label=Custom",
                        "runtime.agent-descriptors.custom.launch-command=custom --acp",
                        "runtime.agent-descriptors.custom.log-format=item-json",
                        "runtime.agent-descriptors.custom.usage-format=item-json");
    }

    @Test
    void customAgentUsesConfiguredLogFormatAndUnknownAgentKeepsRawText() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        var runs = mock(ExecutionRunRepository.class);
        var executions = mock(ExecutionNodeExecutionRepository.class);
        var paths = mock(RunWorkspacePaths.class);
        var run = RunEntity.builder().id(runId).flowSnapshotJson("{\"coding_agent\":\"custom\"}").build();
        var execution = NodeExecutionEntity.builder().id(executionId).runId(runId)
                .nodeId("work").nodeKind("ai").attemptNo(1).build();
        when(runs.findById(runId)).thenReturn(Optional.of(run));
        when(executions.findByIdAndRunId(executionId, runId)).thenReturn(Optional.of(execution));
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(workspace);
        when(paths.resolveRunScopeRoot(workspace)).thenReturn(workspace.resolve(".hgsdlc"));
        Path log = workspace.resolve(".hgsdlc/nodes/work/attempt-1/agent.stdout.log");
        Files.createDirectories(log.getParent());
        String raw = "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"custom output\"}}\n";
        Files.writeString(log, raw);

        context().withUserConfiguration(NodeLogService.class)
                .withBean(ExecutionRunRepository.class, () -> runs)
                .withBean(ExecutionNodeExecutionRepository.class, () -> executions)
                .withBean(RunWorkspacePaths.class, () -> paths)
                .withBean(WorkspacePort.class, DefaultWorkspaceAdapter::new)
                .run(context -> {
                    var service = context.getBean(NodeLogService.class);
                    assertEquals("custom output\n", service.readNodeLog(runId, executionId, 0).content());
                    run.setFlowSnapshotJson("{}");
                    assertEquals("custom output\n", service.readNodeLog(runId, executionId, 0).content());
                    run.setFlowSnapshotJson("{\"coding_agent\":\"removed\"}");
                    assertEquals(raw, service.readNodeLog(runId, executionId, 0).content());
                });
    }

    @Test
    void customAgentUsesConfiguredUsageFormat() throws Exception {
        Path stdout = workspace.resolve("stdout.log");
        Files.writeString(stdout, "{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":12,\"output_tokens\":7}}\n");
        var tx = mock(TokenUsageTxService.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).build();
        var execution = NodeExecutionEntity.builder().id(UUID.randomUUID()).build();
        context().withUserConfiguration(TokenUsageCaptureService.class,
                        CodexTokenUsageParser.class, FallbackTokenUsageParser.class)
                .withBean(TokenUsageTxService.class, () -> tx)
                .run(context -> {
                    context.getBean(TokenUsageCaptureService.class)
                            .captureAfterAiInvocation(run, execution, "custom", stdout, null, 0);
                    var result = ArgumentCaptor.forClass(AgentTokenUsageParseResult.class);
                    verify(tx).persistCapturedUsage(eq(run.getId()), eq(execution.getId()), eq("custom"), result.capture());
                    assertTrue(result.getValue().usage().known());
                    assertEquals(12, result.getValue().usage().inputTokens());
                    assertEquals(7, result.getValue().usage().outputTokens());
                });
    }
}
