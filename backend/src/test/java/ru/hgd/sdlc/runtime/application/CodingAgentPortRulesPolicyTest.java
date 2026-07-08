package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AgentSessionCommandMode;
import ru.hgd.sdlc.application.execution.AgentInvocationContext;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.catalog.rule.RuleProvider;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class CodingAgentPortRulesPolicyTest {

    @TempDir
    Path tempDir;

    @Test
    void flowOnlyWithEmptyRulesDoesNotCreateAgentRulesFile() throws Exception {
        TestHarness harness = new TestHarness("flow_only");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = nodeModel(List.of());

        Path projectRoot = tempDir.resolve("project-flow-empty");
        Path nodeRoot = tempDir.resolve("node-flow-empty");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "flow_only"
        ));

        Assertions.assertFalse(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertEquals("none", harness.captureRulesSource());
    }

    @Test
    void flowOnlyWithRulesCreatesRuntimeRulesFileFromFlowRules() throws Exception {
        TestHarness harness = new TestHarness("flow_only");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of("rule.alpha"));
        NodeModel node = nodeModel(List.of());

        RuleVersion rule = RuleVersion.builder()
                .id(UUID.randomUUID())
                .canonicalName("rule.alpha")
                .codingAgent(RuleProvider.QWEN)
                .ruleMarkdown("# Rule Alpha")
                .build();
        Mockito.when(harness.ruleRepository.findFirstByCanonicalName("rule.alpha")).thenReturn(Optional.of(rule));
        Mockito.when(harness.catalogContentResolver.resolveRuleMarkdown(rule)).thenReturn("# Rule Alpha");

        Path projectRoot = tempDir.resolve("project-flow-rules");
        Path nodeRoot = tempDir.resolve("node-flow-rules");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "flow_only"
        ));

        Path rulesPath = projectRoot.resolve("QWEN.md");
        Assertions.assertTrue(Files.exists(rulesPath));
        Assertions.assertTrue(Files.readString(rulesPath, StandardCharsets.UTF_8).contains("rule.alpha"));
        Assertions.assertEquals("flow", harness.captureRulesSource());
    }

    @Test
    void flowRulesWriteManagedExcludeBlockInsideGitRepo() throws Exception {
        TestHarness harness = new TestHarness("flow_only");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of("rule.alpha"));
        NodeModel node = nodeModel(List.of());

        RuleVersion rule = RuleVersion.builder()
                .id(UUID.randomUUID())
                .canonicalName("rule.alpha")
                .codingAgent(RuleProvider.QWEN)
                .ruleMarkdown("# Rule Alpha")
                .build();
        Mockito.when(harness.ruleRepository.findFirstByCanonicalName("rule.alpha")).thenReturn(Optional.of(rule));
        Mockito.when(harness.catalogContentResolver.resolveRuleMarkdown(rule)).thenReturn("# Rule Alpha");

        Path projectRoot = tempDir.resolve("project-flow-exclude");
        Path nodeRoot = tempDir.resolve("node-flow-exclude");
        Files.createDirectories(projectRoot.resolve(".git"));
        Files.createDirectories(nodeRoot);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "flow_only"
        ));

        String exclude = Files.readString(projectRoot.resolve(".git/info/exclude"), StandardCharsets.UTF_8);
        // The entry lives inside the managed block so quarantine restore can remove it wholesale.
        Assertions.assertTrue(exclude.contains("QWEN.md"), exclude);
        Assertions.assertTrue(exclude.contains("hgsdlc runtime rules"), exclude);

        // Repeated materialization must not accumulate duplicate blocks.
        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "flow_only"
        ));
        String excludeAfterRepeat = Files.readString(projectRoot.resolve(".git/info/exclude"), StandardCharsets.UTF_8);
        Assertions.assertEquals(exclude, excludeAfterRepeat);
    }

    @Test
    void projectOnlyDoesNotOverwriteProjectRulesFile() throws Exception {
        TestHarness harness = new TestHarness("project_only");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of("rule.alpha"));
        NodeModel node = nodeModel(List.of());

        RuleVersion rule = RuleVersion.builder()
                .id(UUID.randomUUID())
                .canonicalName("rule.alpha")
                .codingAgent(RuleProvider.QWEN)
                .ruleMarkdown("# Rule Alpha")
                .build();
        Mockito.when(harness.ruleRepository.findFirstByCanonicalName("rule.alpha")).thenReturn(Optional.of(rule));

        Path projectRoot = tempDir.resolve("project-only");
        Path nodeRoot = tempDir.resolve("node-project-only");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Path projectRulesPath = projectRoot.resolve("QWEN.md");
        Files.writeString(projectRulesPath, "project rules", StandardCharsets.UTF_8);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "project_only"
        ));

        Assertions.assertEquals("project rules", Files.readString(projectRulesPath, StandardCharsets.UTF_8));
        Assertions.assertEquals("project", harness.captureRulesSource());
    }

    @Test
    void smartUsesFlowRulesWhenFlowReferencesRules() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of("rule.alpha"));
        NodeModel node = nodeModel(List.of());

        RuleVersion rule = RuleVersion.builder()
                .id(UUID.randomUUID())
                .canonicalName("rule.alpha")
                .codingAgent(RuleProvider.QWEN)
                .ruleMarkdown("# Rule Alpha")
                .build();
        Mockito.when(harness.ruleRepository.findFirstByCanonicalName("rule.alpha")).thenReturn(Optional.of(rule));
        Mockito.when(harness.catalogContentResolver.resolveRuleMarkdown(rule)).thenReturn("# Rule Alpha");

        Path projectRoot = tempDir.resolve("project-smart-flow");
        Path nodeRoot = tempDir.resolve("node-smart-flow");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);

        AgentInvocationContext context = harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Assertions.assertTrue(Files.exists(projectRoot.resolve("QWEN.md")));
        Assertions.assertEquals("flow", harness.captureRulesSource());
        Assertions.assertFalse(context.command().get(2).contains("RULES_NOT_FOUND_AFTER_INIT"));
    }

    @Test
    void smartUsesProjectRulesWhenFlowHasNoRulesAndProjectRulesExist() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = nodeModel(List.of());

        Path projectRoot = tempDir.resolve("project-smart-project");
        Path nodeRoot = tempDir.resolve("node-smart-project");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project rules", StandardCharsets.UTF_8);

        AgentInvocationContext context = harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Assertions.assertEquals("project", harness.captureRulesSource());
        Assertions.assertFalse(context.command().get(2).contains("RULES_NOT_FOUND_AFTER_INIT"));
        Assertions.assertFalse(context.command().get(2).contains("qwen init"));
    }

    @Test
    void smartRunsInitWhenNoFlowOrProjectRules() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = nodeModel(List.of());

        Path projectRoot = tempDir.resolve("project-smart-init");
        Path nodeRoot = tempDir.resolve("node-smart-init");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);

        AgentInvocationContext context = harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Assertions.assertEquals("init", harness.captureRulesSource());
        String script = context.command().get(2);
        Assertions.assertTrue(script.contains("qwen init"));
        Assertions.assertTrue(script.contains("RULES_NOT_FOUND_AFTER_INIT"));
    }

    @Test
    void materializeSubstitutesModelPlaceholderInLaunchCommand() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = NodeModel.builder()
                .id("node-1")
                .instruction("Do work")
                .model("sonnet-4")
                .skillRefs(List.of())
                .build();

        Mockito.when(harness.settingsService.getRuntimeAgentLaunchCommand("qwen"))
                .thenReturn("qwen --model {{MODEL}} --approval-mode yolo {{PROMPT}}");

        Path projectRoot = tempDir.resolve("project-model");
        Path nodeRoot = tempDir.resolve("node-model");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project rules", StandardCharsets.UTF_8);

        AgentInvocationContext context = harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                node.getModel(),
                "smart"
        ));

        Assertions.assertTrue(context.command().get(2).contains("--model sonnet-4"));
    }

    @Test
    void materializeWritesReferencedSubagentsIntoAgentWorkspace() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = NodeModel.builder()
                .id("node-1")
                .instruction("Do work")
                .skillRefs(List.of())
                .subagentRefs(List.of("reviewer@1.0"))
                .build();
        SubagentVersion subagent = SubagentVersion.builder()
                .id(UUID.randomUUID())
                .subagentId("reviewer")
                .canonicalName("reviewer@1.0")
                .version("1.0")
                .codingAgent(SubagentProvider.QWEN)
                .definitionContent("# Reviewer subagent")
                .build();
        Mockito.when(harness.subagentRepository.findFirstByCanonicalName("reviewer@1.0"))
                .thenReturn(Optional.of(subagent));
        Mockito.when(harness.catalogContentResolver.resolveSubagentDefinition(subagent))
                .thenReturn("# Reviewer subagent");

        Path projectRoot = tempDir.resolve("project-subagents");
        Path nodeRoot = tempDir.resolve("node-subagents");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project rules", StandardCharsets.UTF_8);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Path subagentFile = projectRoot.resolve(".qwen/agents/reviewer.md");
        Assertions.assertTrue(Files.exists(subagentFile));
        Assertions.assertEquals("# Reviewer subagent", Files.readString(subagentFile, StandardCharsets.UTF_8));
        Mockito.verify(harness.auditTxService).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.eq(execution.getId()),
                Mockito.isNull(),
                Mockito.eq("subagents_materialized"),
                Mockito.any(),
                Mockito.eq("runtime"),
                Mockito.argThat((payload) -> payload instanceof Map<?, ?> payloadMap
                        && payloadMap.get("agents_root").toString().endsWith(".qwen/agents")
                        && List.of("reviewer@1.0").equals(payloadMap.get("subagent_refs")))
        );
    }

    @Test
    void materializeWritesReferencedGigacodeSubagentsIntoGigacodeWorkspace() throws Exception {
        TestHarness harness = new TestHarness("smart", "gigacode");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of(), "gigacode");
        NodeModel node = NodeModel.builder()
                .id("ai-review-request")
                .instruction("Do work")
                .skillRefs(List.of())
                .subagentRefs(List.of("aidlc-gigacode-code-reviewer@1.0"))
                .build();
        SubagentVersion subagent = SubagentVersion.builder()
                .id(UUID.randomUUID())
                .subagentId("aidlc-gigacode-code-reviewer")
                .canonicalName("aidlc-gigacode-code-reviewer@1.0")
                .version("1.0")
                .codingAgent(SubagentProvider.GIGACODE)
                .definitionContent("# AIDLC GigaCode Code Reviewer")
                .build();
        Mockito.when(harness.subagentRepository.findFirstByCanonicalName("aidlc-gigacode-code-reviewer@1.0"))
                .thenReturn(Optional.of(subagent));
        Mockito.when(harness.catalogContentResolver.resolveSubagentDefinition(subagent))
                .thenReturn("# AIDLC GigaCode Code Reviewer");

        Path projectRoot = tempDir.resolve("project-gigacode-subagents");
        Path nodeRoot = tempDir.resolve("node-gigacode-subagents");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project rules", StandardCharsets.UTF_8);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Path subagentFile = projectRoot.resolve(".gigacode/agents/aidlc-gigacode-code-reviewer.md");
        Assertions.assertTrue(Files.exists(subagentFile));
        Assertions.assertEquals("# AIDLC GigaCode Code Reviewer", Files.readString(subagentFile, StandardCharsets.UTF_8));
        Mockito.verify(harness.auditTxService).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.eq(execution.getId()),
                Mockito.isNull(),
                Mockito.eq("subagents_materialized"),
                Mockito.any(),
                Mockito.eq("runtime"),
                Mockito.argThat((payload) -> payload instanceof Map<?, ?> payloadMap
                        && payloadMap.get("agents_root").toString().endsWith(".gigacode/agents")
                        && List.of("aidlc-gigacode-code-reviewer@1.0").equals(payloadMap.get("subagent_refs")))
        );
    }

    @Test
    void materializeDoesNotCreateAgentsDirectoryWhenNodeHasNoSubagentRefs() throws Exception {
        TestHarness harness = new TestHarness("smart");
        RunEntity run = newRun();
        NodeExecutionEntity execution = newExecution(run.getId());
        FlowModel flow = flowModel(List.of());
        NodeModel node = nodeModel(List.of());

        Path projectRoot = tempDir.resolve("project-no-subagents");
        Path nodeRoot = tempDir.resolve("node-no-subagents");
        Files.createDirectories(projectRoot);
        Files.createDirectories(nodeRoot);
        Files.writeString(projectRoot.resolve("AGENT.md"), "project rules", StandardCharsets.UTF_8);

        harness.materialize(new CodingAgentPort.MaterializationRequest(
                run,
                flow,
                node,
                execution,
                List.of(),
                projectRoot,
                nodeRoot,
                List.of(),
                AgentSessionCommandMode.NEW_SESSION,
                null,
                null,
                "smart"
        ));

        Assertions.assertFalse(Files.exists(projectRoot.resolve(".qwen/agents")));
        Mockito.verify(harness.subagentRepository, Mockito.never()).findFirstByCanonicalName(Mockito.anyString());
        Mockito.verify(harness.auditTxService, Mockito.never()).appendAudit(
                Mockito.any(),
                Mockito.any(),
                Mockito.any(),
                Mockito.eq("subagents_materialized"),
                Mockito.any(),
                Mockito.any(),
                Mockito.any()
        );
    }

    private RunEntity newRun() {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
    }

    private NodeExecutionEntity newExecution(UUID runId) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();
    }

    private FlowModel flowModel(List<String> ruleRefs) {
        return flowModel(ruleRefs, "qwen");
    }

    private FlowModel flowModel(List<String> ruleRefs, String codingAgent) {
        return FlowModel.builder()
                .id("flow-1")
                .canonicalName("flow.sample")
                .codingAgent(codingAgent)
                .ruleRefs(ruleRefs)
                .build();
    }

    private NodeModel nodeModel(List<String> skillRefs) {
        return NodeModel.builder()
                .id("node-1")
                .instruction("Do work")
                .skillRefs(skillRefs)
                .build();
    }

    private static final class TestHarness {
        private final RuleRepository ruleRepository = Mockito.mock(RuleRepository.class);
        private final SkillRepository skillRepository = Mockito.mock(SkillRepository.class);
        private final ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository subagentRepository = Mockito.mock(ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository.class);
        private final AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        private final AgentPromptBuilder agentPromptBuilder = Mockito.mock(AgentPromptBuilder.class);
        private final CatalogContentResolver catalogContentResolver = Mockito.mock(CatalogContentResolver.class);
        private final WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        private final SettingsService settingsService = Mockito.mock(SettingsService.class);
        private final CodingAgentPort port;
        private final String codingAgent;

        private TestHarness(String rulesPolicy) {
            this(rulesPolicy, "qwen");
        }

        private TestHarness(String rulesPolicy, String codingAgent) {
            this.codingAgent = codingAgent;
            Mockito.when(settingsService.getRuntimeAgentRulesPolicy(codingAgent)).thenReturn(rulesPolicy);
            Mockito.when(settingsService.getRuntimeAgentLaunchCommand(codingAgent))
                    .thenReturn(codingAgent + " --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}");
            Mockito.when(settingsService.getRuntimeAgentInitCommand(codingAgent)).thenReturn(codingAgent + " init");
            Mockito.when(agentPromptBuilder.build(
                    Mockito.any(),
                    Mockito.any(),
                    Mockito.any(),
                    Mockito.any(),
                    Mockito.anyList(),
                    Mockito.anyList()
            )).thenReturn(new AgentPromptBuilder.AgentPromptPackage(
                    new AgentPromptBuilder.AgentInput(
                            true,
                            "task",
                            List.of(),
                            List.of(),
                            List.of(),
                            false,
                            false,
                            List.of(),
                            List.of(),
                            "node-1",
                            1
                    ),
                    "prompt body",
                    "checksum"
            ));
            this.port = new TestCodingAgentPort(
                    ruleRepository,
                    skillRepository,
                    subagentRepository,
                    auditTxService,
                    agentPromptBuilder,
                    catalogContentResolver,
                    workspacePort,
                    settingsService,
                    codingAgent
            );
        }

        private AgentInvocationContext materialize(CodingAgentPort.MaterializationRequest request) throws Exception {
            return port.materializeWorkspace(request);
        }

        @SuppressWarnings("unchecked")
        private String captureRulesSource() {
            ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
            Mockito.verify(auditTxService, Mockito.atLeastOnce()).appendAudit(
                    Mockito.any(),
                    Mockito.any(),
                    Mockito.isNull(),
                    Mockito.eq("rules_materialized"),
                    Mockito.any(),
                    Mockito.eq("runtime"),
                    payloadCaptor.capture()
            );
            Object payload = payloadCaptor.getValue();
            if (!(payload instanceof Map<?, ?> payloadMap)) {
                return null;
            }
            Object source = payloadMap.get("rules_source");
            return source == null ? null : source.toString();
        }
    }

    private static final class TestCodingAgentPort extends CodingAgentPort {
        private final String codingAgent;

        private TestCodingAgentPort(
                RuleRepository ruleRepository,
                SkillRepository skillRepository,
                ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository subagentRepository,
                AuditTxService auditTxService,
                AgentPromptBuilder agentPromptBuilder,
                CatalogContentResolver catalogContentResolver,
                WorkspacePort workspacePort,
                SettingsService settingsService,
                String codingAgent
        ) {
            super(
                    ruleRepository,
                    skillRepository,
                    subagentRepository,
                    auditTxService,
                    agentPromptBuilder,
                    catalogContentResolver,
                    workspacePort,
                    settingsService
            );
            this.codingAgent = codingAgent;
        }

        @Override
        public String codingAgent() {
            return codingAgent;
        }

        @Override
        public String appendSessionCommand(String baseCommand, AgentSessionCommandMode mode, String sessionId) {
            return baseCommand;
        }
    }
}
