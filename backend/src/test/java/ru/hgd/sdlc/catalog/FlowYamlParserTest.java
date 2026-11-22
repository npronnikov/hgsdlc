package ru.hgd.sdlc.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.AiClarificationConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

class FlowYamlParserTest {

    private static FlowYamlParser parser;

    @BeforeAll
    static void setUp() {
        parser = new FlowYamlParser(new JsonSchemaValidator(new ObjectMapper()));
    }

    @Test
    void nullYamlThrowsValidationException() {
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> parser.parse(null)
        );
        Assertions.assertEquals("flow_yaml is required", ex.getMessage());
    }

    @Test
    void blankYamlThrowsValidationException() {
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> parser.parse("   ")
        );
        Assertions.assertEquals("flow_yaml is required", ex.getMessage());
    }

    @Test
    void invalidYamlSyntaxThrowsValidationException() {
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> parser.parse("key: [unclosed")
        );
        Assertions.assertTrue(ex.getMessage().startsWith("Invalid flow_yaml:"),
                "Expected message to start with 'Invalid flow_yaml:' but was: " + ex.getMessage());
    }

    @Test
    void oversizedYamlReportsTheDocumentLimit() {
        String yaml = "description: |\n  " + "x".repeat(3_200_000);
        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> parser.parse(yaml));
        Assertions.assertEquals("Invalid flow_yaml: document exceeds the limit of 3145728 code points", ex.getMessage());
    }

    @Test
    void missingRequiredTopLevelFieldThrowsValidationException() {
        // Missing start_node_id
        String yaml = """
                id: test
                version: "1.0"
                canonical_name: test@1.0
                title: Test Flow
                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        Assertions.assertThrows(ValidationException.class, () -> parser.parse(yaml));
    }

    @Test
    void unknownNodeTypeThrowsValidationException() {
        String yaml = """
                id: test
                version: "1.0"
                canonical_name: test@1.0
                title: Test Flow
                start_node_id: step
                failure_node_id: step
                nodes:
                  - id: step
                    title: Unknown step
                    type: robot_arm
                    execution_context: []
                """;
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> parser.parse(yaml)
        );
        Assertions.assertTrue(ex.getMessage().startsWith("Node "));
        Assertions.assertTrue(ex.getMessage().contains("Unsupported node type or kind"));
    }

    @Test
    void clarificationAssigneeRemainsOptionalInSnapshot() throws Exception {
        ObjectMapper json = new ObjectMapper();
        for (AiClarificationConfig config : List.of(new AiClarificationConfig(false, null),
                new AiClarificationConfig(true, null), new AiClarificationConfig(true, "TEAM_MEMBER"))) {
            String yamlConfig = "    clarification:\n      enabled: " + config.enabled() + "\n";
            if (config.assignee() != null) {
                yamlConfig += "      assignee: team_member\n";
            }
            FlowModel flow = parser.parse(clarificationFlowYaml("ai", yamlConfig));
            Assertions.assertTrue(new FlowValidator(CatalogTextLength.CODE_POINTS).validate(flow).isEmpty());
            var snapshot = json.valueToTree(flow);
            var node = snapshot.path("nodes").get(0);
            Assertions.assertEquals(config.assignee() != null, node.path("clarification").has("assignee"));
            Assertions.assertEquals(config, json.treeToValue(node, NodeModel.class).getClarification());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{enabled: 'true'}", "{enabled: true, assignee: [DEV]}",
            "{enabled: true, assignee: ADMIN}", "{enabled: true, assignee: null}", "{assignee: QA}", "true"})
    void invalidClarificationIdentifiesNode(String clarification) {
        var error = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(clarificationFlowYaml("ai", "    clarification: " + clarification + "\n")));
        Assertions.assertTrue(error.getMessage().startsWith("Node work: "));
        Assertions.assertTrue(error.getMessage().contains("clarification"));
    }

    @Test
    void clarificationRequiresAiNodeAndCannotBeUsedAsNodeType() {
        var commandError = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(clarificationFlowYaml("command", "    clarification: {enabled: true}\n")));
        Assertions.assertEquals("Node work: clarification is only allowed for AI nodes", commandError.getMessage());
        var typeError = Assertions.assertThrows(ValidationException.class,
                () -> parser.parse(clarificationFlowYaml("ai_clarification", "")));
        Assertions.assertEquals("Node work: Unsupported node type or kind", typeError.getMessage());
    }

    private String clarificationFlowYaml(String type, String clarificationYaml) {
        return """
                id: test
                version: '1.0'
                canonical_name: test@1.0
                title: Test
                start_node_id: work
                failure_node_id: done
                nodes:
                  - id: work
                    type: %s
                    title: Work
                    instruction: Prepare the report
                    execution_context: []
                    routing_type: static
                    on_success:
                      transition: done
                %s  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(type, clarificationYaml);
    }

    @Test
    void nodeSchemaErrorIdentifiesTheOwningNode() {
        String yaml = """
                id: test
                version: '1.0'
                canonical_name: test@1.0
                title: Test
                start_node_id: work
                failure_node_id: work
                nodes:
                  - id: work
                    type: ai
                    title: Work
                    execution_context: []
                    routing_type: static
                    instruction: 123
                """;
        ValidationException error = Assertions.assertThrows(ValidationException.class, () -> parser.parse(yaml));
        Assertions.assertTrue(error.getMessage().startsWith("Node work: "));
        Assertions.assertTrue(error.getMessage().contains("instruction"));
    }

    @Test
    void commandNodeWithoutCheckpointBeforeRunParses() {
        String yaml = """
                id: test
                version: "1.0"
                canonical_name: test@1.0
                title: Test Flow
                start_node_id: step
                failure_node_id: done
                nodes:
                  - id: step
                    title: Step
                    type: command
                    execution_context: []
                    on_success:
                      transition: done
                  - id: done
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);
        Assertions.assertNotNull(model);
    }

    @Test
    void validTerminalOnlyFlowParses() {
        FlowModel model = parser.parse(terminalOnlyFlowYaml("parser-test-terminal"));

        Assertions.assertEquals("parser-test-terminal", model.getId());
        Assertions.assertEquals("1.0", model.getVersion());
        Assertions.assertEquals("parser-test-terminal@1.0", model.getCanonicalName());
        Assertions.assertEquals("complete", model.getStartNodeId());
        Assertions.assertNotNull(model.getNodes());
        Assertions.assertEquals(1, model.getNodes().size());
        Assertions.assertEquals("complete", model.getNodes().get(0).getId());
    }

    @Test
    void missingMultirepositoryDefaultsToFalse() {
        FlowModel model = parser.parse(terminalOnlyFlowYaml("parser-test-default-multirepo"));

        Assertions.assertEquals(Boolean.FALSE, model.getMultirepository());
        Assertions.assertFalse(model.isMultirepositoryEnabled());
    }

    @Test
    void multirepositoryFlagParsesWhenEnabled() {
        String yaml = """
                id: parser-test-multirepo
                version: "1.0"
                canonical_name: parser-test-multirepo@1.0
                title: Multirepo Flow
                start_node_id: complete
                failure_node_id: complete
                multirepository: true
                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;

        FlowModel model = parser.parse(yaml);

        Assertions.assertEquals(Boolean.TRUE, model.getMultirepository());
        Assertions.assertTrue(model.isMultirepositoryEnabled());
    }

    @Test
    void numericVersionNormalizedToString() {
        String yaml = """
                id: ver-test
                version: 1.0
                canonical_name: ver-test@1.0
                title: Version Test
                start_node_id: complete
                failure_node_id: complete
                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);
        Assertions.assertEquals("1.0", model.getVersion());
    }

    @Test
    void validCommandNodeFlowParses() {
        String yaml = """
                id: cmd-flow
                version: "1.0"
                canonical_name: cmd-flow@1.0
                title: Command Flow
                status: published
                start_node_id: run-cmd
                failure_node_id: done
                nodes:
                  - id: run-cmd
                    title: Run Command
                    type: command
                    execution_context: []
                    instruction: echo hello
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: done
                    on_failure:
                      transition: done

                  - id: done
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);

        Assertions.assertEquals(2, model.getNodes().size());
        Assertions.assertEquals("command", model.getNodes().get(0).getType());
    }

    @Test
    void validHumanApprovalNodeFlowParses() {
        String yaml = """
                id: approval-flow
                version: "1.0"
                canonical_name: approval-flow@1.0
                title: Approval Flow
                status: published
                start_node_id: review
                failure_node_id: done
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: Review the changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: done
                    on_rework:
                      transition: done
                    assignee: TEAM_MEMBER

                  - id: done
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);

        Assertions.assertEquals(2, model.getNodes().size());
        Assertions.assertEquals("human_approval", model.getNodes().get(0).getType());
        Assertions.assertEquals("done", model.getNodes().get(0).getHandlerTransition("on_approve"));
    }

    @Test
    void serializedFlowOmitsRuleRefsWhenAbsent() throws Exception {
        FlowModel model = parser.parse(terminalOnlyFlowYaml("refs-test"));
        String serialized = new ObjectMapper().writeValueAsString(model);
        Assertions.assertFalse(serialized.contains("rule_refs"));
    }

    @Test
    void aiInstructionWithFtlSyntaxParsesWithoutExtraFields() {
        String yaml = """
                id: ftl-flow
                version: "1.0"
                canonical_name: ftl-flow@1.0
                title: FTL Flow
                status: published
                start_node_id: ai-apply
                failure_node_id: failed
                nodes:
                  - id: ai-apply
                    title: Apply
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      <#if step.ai_review.verdict == "rework">
                      Fix: ${step.ai_review.rework_instruction!"(empty)"}
                      <#else>
                      Proceed.
                      </#if>
                    on_success:
                      transition: done
                    on_failure:
                      transition: failed
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                  - id: failed
                    title: Failed
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);
        Assertions.assertEquals(3, model.getNodes().size());
        Assertions.assertTrue(model.getNodes().get(0).getInstruction().contains("step.ai_review.verdict"));
    }

    @Test
    void openspecFullCycleUsesSpecsIndexAsScalarArtifactContract() throws IOException {
        Path workspaceRoot = Path.of("").toAbsolutePath().getParent();
        String yaml = Files.readString(workspaceRoot.resolve(
                "docs/aidlc/flows/openspec-full-cycle/1.0/FLOW.yaml"));
        FlowModel model = parser.parse(yaml);

        NodeModel aiPropose = model.getNodes().stream()
                .filter(node -> "ai-propose".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        NodeModel aiApply = model.getNodes().stream()
                .filter(node -> "ai-apply".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        NodeModel aiVerify = model.getNodes().stream()
                .filter(node -> "ai-verify".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        NodeModel aiArchive = model.getNodes().stream()
                .filter(node -> "ai-archive".equals(node.getId()))
                .findFirst()
                .orElseThrow();

        Assertions.assertTrue(aiPropose.getProducedArtifacts().stream().anyMatch(requirement ->
                        "openspec/changes/*/specs-index.md".equals(requirement.getPath())),
                "ai-propose must publish specs-index.md for downstream nodes");

        Assertions.assertTrue(aiApply.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/proposal.md".equals(entry.getPath())),
                "ai-apply must consume proposal.md");
        Assertions.assertTrue(aiApply.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/specs-index.md".equals(entry.getPath())),
                "ai-apply must consume specs-index.md");
        Assertions.assertFalse(aiApply.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/specs/*/spec.md".equals(entry.getPath())),
                "ai-apply must not consume multiple spec.md files via scalar artifact_ref");

        Assertions.assertTrue(aiVerify.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/proposal.md".equals(entry.getPath())),
                "ai-verify must consume proposal.md");
        Assertions.assertTrue(aiVerify.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/specs-index.md".equals(entry.getPath())),
                "ai-verify must consume specs-index.md");

        Assertions.assertTrue(aiArchive.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/tasks.md".equals(entry.getPath())),
                "ai-archive must consume tasks.md");
        Assertions.assertTrue(aiArchive.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/specs-index.md".equals(entry.getPath())),
                "ai-archive must consume specs-index.md");
        Assertions.assertFalse(aiArchive.getExecutionContext().stream().anyMatch(entry ->
                        "openspec/changes/*/specs/*/spec.md".equals(entry.getPath())),
                "ai-archive must not consume multiple spec.md files via scalar artifact_ref");
    }

    @Test
    void aiNodePreservesSubagentRefsAndApprovalReworkHandler() {
        String yaml = """
                id: subagent-approval-flow
                version: "1.0"
                canonical_name: subagent-approval-flow@1.0
                title: Subagent Approval Flow
                coding_agent: qwen
                start_node_id: ai-review
                failure_node_id: terminal-done
                nodes:
                  - id: ai-review
                    title: Review
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: Review the change.
                    subagent_refs:
                      - reviewer@1.0
                      - tester@1.0
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: human-approval
                  - id: human-approval
                    title: Approve review
                    type: human_approval
                    execution_context: []
                    instruction: Approve or request rework.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: terminal-done
                    on_rework:
                      transition: ai-review
                  - id: terminal-done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);

        List<String> errors = new FlowValidator(CatalogTextLength.CODE_POINTS).validate(model);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
        Assertions.assertEquals("qwen", model.getCodingAgent());

        NodeModel aiNode = model.getNodes().stream()
                .filter(node -> "ai-review".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals(List.of("reviewer@1.0", "tester@1.0"), aiNode.getSubagentRefs());
        Assertions.assertEquals("human-approval", aiNode.getHandlerTransition("on_success"));

        NodeModel approvalGate = model.getNodes().stream()
                .filter(node -> "human-approval".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals("human_approval", approvalGate.getType());
        Assertions.assertEquals("terminal-done", approvalGate.getHandlerTransition("on_approve"));
        Assertions.assertEquals("ai-review", approvalGate.getHandlerTransition("on_rework"));
    }

    @Test
    void aiNodePreservesMcpRefs() {
        FlowModel model = parser.parse("""
                id: mcp-flow
                version: "1.0"
                canonical_name: mcp-flow
                title: MCP Flow
                start_node_id: implement
                failure_node_id: done
                coding_agent: codex
                nodes:
                  - id: implement
                    title: Implement
                    type: ai
                    routing_type: static
                    execution_context: []
                    mcp_refs:
                      - gitverse
                      - architecture-docs
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """);

        Assertions.assertEquals(List.of("gitverse", "architecture-docs"), model.getNodes().getFirst().getMcpRefs());
    }

    @Test
    void dynamicAiNodePreservesCustomHandlers() {
        String yaml = """
                id: dynamic-routing-flow
                version: "1.0"
                canonical_name: dynamic-routing-flow@1.0
                title: Dynamic Routing Flow
                coding_agent: codex
                start_node_id: ai-write
                failure_node_id: terminal-done
                nodes:
                  - id: ai-write
                    title: Write
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: Write the change.
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: ai-route
                  - id: ai-route
                    title: Route
                    type: ai
                    routing_type: dynamic
                    execution_context: []
                    instruction: Select a route.
                    produced_artifacts: []
                    expected_mutations: []
                    on_done:
                      transition: terminal-done
                    on_rework:
                      transition: ai-write
                      max_loop_count: 3
                      keep_changes: true
                      session_policy: new_session
                  - id: terminal-done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
        FlowModel model = parser.parse(yaml);

        List<String> errors = new FlowValidator(CatalogTextLength.CODE_POINTS).validate(model);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);

        NodeModel reworkRouter = model.getNodes().stream()
                .filter(node -> "ai-route".equals(node.getId()))
                .findFirst()
                .orElseThrow();
        Assertions.assertEquals("dynamic", reworkRouter.getRoutingType());
        Assertions.assertEquals("terminal-done", reworkRouter.getHandlerTransition("on_done"));
        Assertions.assertEquals("ai-write", reworkRouter.getHandlerTransition("on_rework"));
        Assertions.assertEquals(3, reworkRouter.getHandlers().get("on_rework").getMaxLoopCount());
        Assertions.assertTrue(reworkRouter.getHandlers().get("on_rework").getKeepChanges());
        Assertions.assertEquals("new_session", reworkRouter.getHandlers().get("on_rework").getSessionPolicy());
    }

    @Test
    void expectedMutationsNodeIdParsesFromYaml() {
        String yaml = """
                id: mutation-node-id
                version: "1.0"
                canonical_name: mutation-node-id@1.0
                title: Mutation Node Id
                start_node_id: mutate
                failure_node_id: done
                nodes:
                  - id: mutate
                    title: Mutate
                    type: command
                    instruction: echo ok
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: "openspec/changes/*/tasks.md"
                        node_id: ai-propose
                        required: true
                    on_success:
                      transition: done
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;

        FlowModel model = parser.parse(yaml);
        NodeModel mutate = model.getNodes().stream()
                .filter(node -> "mutate".equals(node.getId()))
                .findFirst()
                .orElseThrow();

        Assertions.assertEquals(1, mutate.getExpectedMutations().size());
        Assertions.assertEquals("ai-propose", mutate.getExpectedMutations().getFirst().getNodeId());
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Test Flow
                description: Minimal test flow
                status: published
                start_node_id: complete
                failure_node_id: complete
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
}
