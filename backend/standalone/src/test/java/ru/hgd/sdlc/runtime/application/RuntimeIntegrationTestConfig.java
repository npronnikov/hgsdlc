package ru.hgd.sdlc.runtime.application;

import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;

import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpPreparedTurn;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpModelCatalogProbe;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;

@TestConfiguration
public class RuntimeIntegrationTestConfig {
    @Bean
    @Profile("!test-v2")
    public ControllableTaskExecutor taskExecutor() {
        return new ControllableTaskExecutor();
    }

    public static final class ControllableTaskExecutor implements TaskExecutor {
        private String rejectionMessage;

        @Override
        public void execute(Runnable task) {
            if (rejectionMessage != null) {
                throw new TaskRejectedException(rejectionMessage);
            }
            task.run();
        }

        public void rejectSubmissions(String message) {
            rejectionMessage = message;
        }

        public void acceptSubmissions() {
            rejectionMessage = null;
        }
    }

    @Bean
    @Profile("test-v2")
    public AcpModelCatalogProbe stubModelCatalogProbe() {
        return agent -> List.of(new AcpModelInfo("stub-acp-model", "Stub ACP Model", "Integration test runtime model"));
    }

    @Bean
    @Primary
    public AcpRuntimePort stubAcpRuntimePort() {
        return new AcpRuntimePort() {
            @Override
            public AcpPreparedTurn prepareNodeTurn(NodeTurnRequest request) {
                String session = request.sessionOperation() == ru.hgd.sdlc.application.execution.acp.AcpSessionOperation.LOAD_SESSION
                        ? request.sessionId() : "stub-acp-session-" + request.execution().id();
                var model = new AcpModelSelection(request.requestedModel(), request.requestedModel(), "requested");
                return new AcpPreparedTurn(session, model, () -> executeNodeTurn(request), () -> {});
            }

            @Override
            public AcpTurnResult executeNodeTurn(NodeTurnRequest request) {
                try {
                    Files.createDirectories(request.stdoutPath().getParent());
                    String instruction = request.node().instruction();
                    StringBuilder stdout = new StringBuilder();
                    stdout.append("{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"stub ai output\"}}}\n");
                    if (instruction != null && instruction.contains("[[TOKEN_USAGE_CODEX]]")) {
                        stdout.append("{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":120,\"output_tokens\":45,")
                                .append("\"cached_input_tokens\":8,\"cache_creation_input_tokens\":2,")
                                .append("\"cache_read_input_tokens\":6,\"reasoning_output_tokens\":9,\"total_tokens\":165}}\n");
                    }
                    if (instruction != null && instruction.contains("[[TOKEN_USAGE_ACP]]")) {
                        stdout.append("{\"type\":\"token_usage\",\"data\":{\"source\":\"acp:session/update.token_usage\",")
                                .append("\"usage\":{\"input_tokens\":321,\"output_tokens\":54,")
                                .append("\"cached_input_tokens\":11,\"cache_creation_input_tokens\":3,")
                                .append("\"cache_read_input_tokens\":8,\"reasoning_output_tokens\":13,\"total_tokens\":375}}}\n");
                    }
                    if (instruction != null && instruction.contains("[[FAIL]]")) {
                        stdout.append("{\"type\":\"error\",\"message\":\"stub failure\"}\n");
                        Files.writeString(request.stdoutPath(), stdout.toString(), StandardCharsets.UTF_8);
                        throw new AcpRuntimeException("AGENT_EXECUTION_FAILED", "stub failure");
                    }
                    stdout.append("{\"type\":\"result\",\"result\":\" done\"}\n");
                    Files.writeString(request.stdoutPath(), stdout.toString(), StandardCharsets.UTF_8);
                    return new AcpTurnResult(
                            request.sessionOperation() == ru.hgd.sdlc.application.execution.acp.AcpSessionOperation.LOAD_SESSION
                                    ? request.sessionId()
                                    : "stub-acp-session-" + request.execution().id(),
                            new AcpModelSelection(request.requestedModel(), request.requestedModel(), "requested"),
                            "end_turn",
                            "stub ai output done"
                    );
                } catch (IOException ex) {
                    throw new AcpRuntimeException("ACP_TEST_RUNTIME_FAILED", ex.getMessage());
                }
            }

            @Override
            public AcpTurnResult executeAskTurn(
                    AskTurnRequest request,
                    ru.hgd.sdlc.application.execution.acp.AcpTurnListener listener
            ) {
                listener.onMessage("stub ask answer");
                return new AcpTurnResult(
                        request.sessionId(),
                        new AcpModelSelection(request.requestedModel(), request.requestedModel(), "requested"),
                        "end_turn",
                        "stub ask answer"
                );
            }

            @Override
            public void cancelTurn(CancelTurnRequest request) {
            }

            @Override
            public AcpSessionModels loadSessionModels(SessionModelsRequest request) {
                return new AcpSessionModels(
                        List.of(new AcpModelInfo("stub-acp-model", "Stub ACP Model", "Integration test runtime model")),
                        "stub-acp-model"
                );
            }
        };
    }

    @Bean
    public CodingAgentPort stubCodingAgentStrategy(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new StubCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );

    }

    private static final class StubCodingAgentStrategy extends CodingAgentPort {
        private static final String REWORK_ONCE_MARKER = "[[CRITIC_REWORK_ONCE]]";
        private static final String ALWAYS_REWORK_MARKER = "[[CRITIC_ALWAYS_REWORK]]";

        public StubCodingAgentStrategy(
                SkillRepository skillRepository,
                SubagentRepository subagentRepository,
                AuditTxService auditTxService,
                AgentPromptBuilder agentPromptBuilder,
                CatalogContentResolver catalogContentResolver,
                WorkspacePort workspacePort
        ) {
            super(
                    skillRepository,
                    subagentRepository,
                    auditTxService,
                    agentPromptBuilder,
                    catalogContentResolver,
                    workspacePort
            );
        }

        @Override
        public String codingAgent() {
            return "codex";
        }

        @Override
        public AgentInvocationContext materializeWorkspace(MaterializationRequest request) throws CodingAgentException {
            try {
                Path workingRoot = request.workingRoot();
                Path nodeExecutionRoot = request.nodeExecutionRoot();
                NodeExecutionEntity execution = request.execution();
                createDirectories(workingRoot.resolve(".stub").resolve("skills"));
                createDirectories(nodeExecutionRoot);

                Path rulesPath = workingRoot.resolve(".stub").resolve("STUB.md");
                Path promptPath = nodeExecutionRoot.resolve("prompt.md");
                Path skillsRoot = workingRoot.resolve(".stub").resolve("skills");
                Path stdoutPath = nodeExecutionRoot.resolve("agent.stdout.log");
                Path stderrPath = nodeExecutionRoot.resolve("agent.stderr.log");

                String prompt = buildPrompt(request);
                String checksum = ChecksumUtil.sha256(prompt);
                boolean startNode = request.flowModel() != null
                        && request.flowModel().getStartNodeId() != null
                        && request.flowModel().getStartNodeId().equals(request.node().getId());
                String task = request.node().getInstruction();
                AgentPromptBuilder.AgentInput agentInput = new AgentPromptBuilder.AgentInput(
                        startNode,
                        task,
                        summarizeInputs(request.resolvedContext()),
                        List.of(),
                        List.of(),
                        false,
                        false,
                        request.workflowProgress() == null ? List.of() : request.workflowProgress(),
                        request.node().getSkillRefs() == null ? List.of() : request.node().getSkillRefs(),
                        request.node().getSubagentRefs() == null ? List.of() : request.node().getSubagentRefs(),
                        request.node().getId(),
                        request.execution().getAttemptNo()
                );
                AgentPromptBuilder.AgentPromptPackage promptPackage = new AgentPromptBuilder.AgentPromptPackage(
                        agentInput,
                        prompt,
                        checksum
                );

                writeFile(rulesPath, "# Stub rules\n\nRuntime integration test strategy\n");
                writeFile(promptPath, prompt);
                materializeDeclaredArtifacts(request);
                writeStepSummaryIfNeeded(request, nodeExecutionRoot);

                return new AgentInvocationContext(
                        workingRoot,
                        promptPath,
                        skillsRoot,
                        stdoutPath,
                        stderrPath,
                        promptPackage
                );
            } catch (IOException ex) {
                throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Stub strategy failed: " + ex.getMessage());
            }
        }

        private String buildPrompt(MaterializationRequest request) {
            StringBuilder sb = new StringBuilder();
            sb.append("Instruction:\n");
            if (request.node().getInstruction() != null) {
                sb.append(request.node().getInstruction());
            }
            return sb.toString();
        }

        private List<String> summarizeInputs(List<Map<String, Object>> resolvedContext) {
            if (resolvedContext == null || resolvedContext.isEmpty()) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (Map<String, Object> item : resolvedContext) {
                if (item == null) {
                    continue;
                }
                Object type = item.get("type");
                Object path = item.get("path");
                result.add(String.valueOf(type) + ":" + String.valueOf(path));
            }
            return result;
        }

        private void materializeDeclaredArtifacts(MaterializationRequest request) throws IOException {
            List<PathRequirement> produced = request.node().getProducedArtifacts() == null
                    ? List.of()
                    : request.node().getProducedArtifacts();
            for (PathRequirement requirement : produced) {
                if (requirement == null || requirement.getPath() == null || requirement.getPath().isBlank()) {
                    continue;
                }
                if (requirement.getPath().contains("*")) {
                    continue;
                }
                Path target = "project".equals(normalizeScope(requirement.getScope()))
                        ? request.projectRoot().resolve(requirement.getPath()).normalize()
                        : request.nodeExecutionRoot().resolve(requirement.getPath()).normalize();
                createDirectories(target.getParent());
                writeFile(
                        target,
                        "# Stub artifact\n\nnode=" + request.node().getId() + "\nattempt=" + request.execution().getAttemptNo() + "\n"
                );
            }
        }

        private String normalizeScope(String rawScope) {
            if (rawScope == null) {
                return "run";
            }
            String normalized = rawScope.trim().toLowerCase(Locale.ROOT);
            return "project".equals(normalized) ? "project" : "run";
        }

        private void writeStepSummaryIfNeeded(MaterializationRequest request, Path nodeExecutionRoot) throws IOException {
            StepSummaryDirective directive = resolveStepSummaryDirective(
                    request.node().getInstruction(),
                    request.execution().getAttemptNo()
            );
            if (directive == null) {
                return;
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("step_id", request.node().getId());
            summary.put("attempt", request.execution().getAttemptNo());
            summary.put("status", "done");
            summary.put("actions", List.of("stub ai output"));
            summary.put("route", directive.route());
            Path stepSummaryPath = nodeExecutionRoot.resolve("step-summary.json");
            writeFile(stepSummaryPath, new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(summary));
        }

        private StepSummaryDirective resolveStepSummaryDirective(String instruction, int attemptNo) {
            if (instruction == null) {
                return null;
            }
            if (instruction.contains(ALWAYS_REWORK_MARKER)) {
                return new StepSummaryDirective("on_rework");
            }
            if (instruction.contains(REWORK_ONCE_MARKER)) {
                if (attemptNo <= 1) {
                    return new StepSummaryDirective("on_rework");
                }
                return new StepSummaryDirective("on_done");
            }
            return null;
        }

        private void writeFile(Path path, String content) throws IOException {
            createDirectories(path.getParent());
            Files.writeString(path, content, StandardCharsets.UTF_8);
        }

        private void createDirectories(Path path) throws IOException {
            if (path != null) {
                Files.createDirectories(path);
            }
        }

        private record StepSummaryDirective(String route) {}

    }
}
