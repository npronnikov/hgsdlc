package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;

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
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.application.settings.SettingsService;

@TestConfiguration
public class RuntimeIntegrationTestConfig {
    @Bean
    public TaskExecutor taskExecutor() {
        return Runnable::run;
    }

    @Bean
    public CodingAgentPort stubCodingAgentStrategy(
            RuleRepository ruleRepository,
            SkillRepository skillRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService,
            AgentWorkspaceQuarantineService agentWorkspaceQuarantineService
    ) {
        return new StubCodingAgentStrategy(
                ruleRepository,
                skillRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService,
                agentWorkspaceQuarantineService
        );

    }

    private static final class StubCodingAgentStrategy extends CodingAgentPort {
        private static final String FAIL_MARKER = "[[FAIL]]";
        private static final String REWORK_ONCE_MARKER = "[[CRITIC_REWORK_ONCE]]";
        private static final String ALWAYS_REWORK_MARKER = "[[CRITIC_ALWAYS_REWORK]]";
        private static final String TOKEN_USAGE_CODEX_MARKER = "[[TOKEN_USAGE_CODEX]]";

        public StubCodingAgentStrategy(
                RuleRepository ruleRepository,
                SkillRepository skillRepository,
                AuditTxService auditTxService,
                AgentPromptBuilder agentPromptBuilder,
                CatalogContentResolver catalogContentResolver,
                WorkspacePort workspacePort,
                SettingsService settingsService,
                AgentWorkspaceQuarantineService agentWorkspaceQuarantineService
        ) {
            super(
                    ruleRepository,
                    skillRepository,
                    auditTxService,
                    agentPromptBuilder,
                    catalogContentResolver,
                    workspacePort,
                    settingsService,
                    agentWorkspaceQuarantineService
            );
        }

        @Override
        public String codingAgent() {
            return "codex";
        }

        @Override
        public String appendSessionCommand(String baseCommand, AgentSessionCommandMode mode, String sessionId) {
            if (mode == null || sessionId == null || sessionId.isBlank()) {
                return baseCommand;
            }
            if (mode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
                return baseCommand + " --resume " + shellQuote(sessionId);
            }
            return baseCommand + " --session-id " + shellQuote(sessionId);
        }

        @Override
        public AgentInvocationContext materializeWorkspace(MaterializationRequest request) throws CodingAgentException {
            try {
                Path projectRoot = request.projectRoot();
                Path nodeExecutionRoot = request.nodeExecutionRoot();
                NodeExecutionEntity execution = request.execution();
                createDirectories(projectRoot.resolve(".stub").resolve("skills"));
                createDirectories(nodeExecutionRoot);

                Path rulesPath = projectRoot.resolve(".stub").resolve("STUB.md");
                Path promptPath = nodeExecutionRoot.resolve("prompt.md");
                Path skillsRoot = projectRoot.resolve(".stub").resolve("skills");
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

                boolean shouldFail = shouldFail(request.node().getInstruction());
                String tokenUsageScript = shouldEmitCodexTokenUsage(request.node().getInstruction())
                        ? "echo '{\"type\":\"turn.completed\",\"usage\":{\"input_tokens\":120,\"output_tokens\":45,"
                                + "\"cached_input_tokens\":8,\"cache_creation_input_tokens\":2,"
                                + "\"cache_read_input_tokens\":6,\"reasoning_output_tokens\":9,\"total_tokens\":165}}'; "
                        : "";
                String script = shouldFail
                        ? "echo '{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"stub ai output\"}}}'; "
                                + tokenUsageScript
                                + "echo '{\"type\":\"error\",\"message\":\"stub failure\"}'; exit 1"
                        : "echo '{\"type\":\"stream_event\",\"event\":{\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"stub ai output\"}}}'; "
                                + tokenUsageScript
                                + "echo '{\"type\":\"result\",\"result\":\" done\"}'; exit 0";

                return new AgentInvocationContext(
                        projectRoot,
                        List.of("bash", "-lc", script),
                        promptPath,
                        rulesPath,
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

        private boolean shouldFail(String instruction) {
            return instruction != null && instruction.contains(FAIL_MARKER);
        }

        private boolean shouldEmitCodexTokenUsage(String instruction) {
            return instruction != null && instruction.contains(TOKEN_USAGE_CODEX_MARKER);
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
