package ru.hgd.sdlc.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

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
        Assertions.assertEquals("Unsupported node type or kind", ex.getMessage());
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
        Assertions.assertNotNull(model.getRuleRefs()); // normalized to empty list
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
                rule_refs: []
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
                rule_refs: []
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
                    allowed_roles:
                      - FLOW_CONFIGURATOR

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
    void ruleRefsNormalizedToEmptyListWhenAbsent() {
        FlowModel model = parser.parse(terminalOnlyFlowYaml("refs-test"));
        Assertions.assertNotNull(model.getRuleRefs());
        Assertions.assertTrue(model.getRuleRefs().isEmpty());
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
    void checkpointBeforeRunParsesForExecutorNodes() {
        String yaml = """
                id: checkpoint-flow
                version: "1.0"
                canonical_name: checkpoint-flow@1.0
                title: Checkpoint Flow
                start_node_id: ai-step
                failure_node_id: done
                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: dynamic
                    checkpoint_before_run: false
                    execution_context: []
                    on_success:
                      transition: done
                    on_rework:
                      transition: ai-step
                      max_loop_count: 2
                      keep_changes: true
                      session_policy: resume_previous_session
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;

        FlowModel model = parser.parse(yaml);

        Assertions.assertEquals(Boolean.FALSE, model.getNodes().get(0).getCheckpointBeforeRun());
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
