package ru.hgd.sdlc.flow;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

class FlowValidatorTest {

    private final FlowValidator validator = new FlowValidator(CatalogTextLength.CODE_POINTS);

    @Test
    void supplementaryCharactersFitPostgresMetadataLimits() {
        FlowModel flow = flowWithExpectedMutation(null);
        flow.setTitle("💡".repeat(128));
        flow.setDescription("💡".repeat(513));

        Assertions.assertEquals(List.of(), validator.validate(flow));
    }

    private static HandlerConfig hc(String transition) {
        return HandlerConfig.builder().transition(transition).build();
    }

    private static HandlerConfig hc(String transition, int maxLoopCount) {
        return HandlerConfig.builder().transition(transition).maxLoopCount(maxLoopCount).build();
    }

    private static Map<String, HandlerConfig> aiHandlers(String onSuccess) {
        Map<String, HandlerConfig> m = new LinkedHashMap<>();
        m.put("on_success", hc(onSuccess));
        return m;
    }

    private static Map<String, HandlerConfig> humanInputHandlers(String onSubmit, String onRework) {
        Map<String, HandlerConfig> m = new LinkedHashMap<>();
        m.put("on_submit", hc(onSubmit));
        m.put("on_rework", hc(onRework));
        return m;
    }

    private static Map<String, HandlerConfig> humanApprovalHandlers(String onApprove, String onRework) {
        Map<String, HandlerConfig> m = new LinkedHashMap<>();
        m.put("on_approve", hc(onApprove));
        m.put("on_rework", hc(onRework));
        return m;
    }

    private static FlowModel flowWithExpectedMutation(PathRequirement expectedMutation) {
        return flowWithExpectedMutation(false, expectedMutation);
    }

    private static FlowModel flowWithExpectedMutation(boolean multirepository, PathRequirement expectedMutation) {
        NodeModel mutate = NodeModel.builder()
                .id("mutate")
                .type("command")
                .instruction("echo ok")
                .executionContext(List.of())
                .expectedMutations(expectedMutation == null ? List.of() : List.of(expectedMutation))
                .handlers(Map.of("on_success", hc("done")))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        return FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("mutate")
                .failureNodeId("done")
                .multirepository(multirepository)
                .nodes(List.of(mutate, done))
                .build();
    }

    @Test
    void approvalAssignmentSemanticValidationAndNormalization() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String fields : List.of("\"assignee\":\"ADMIN\"", "\"reviewers\":[]", "\"reviewers\":[\"qa\",\"QA\"]", "\"reviewers\":[\"TEAM_MEMBER\"]", "\"allowed_roles\":[]")) {
            NodeModel review = mapper.readValue("{\"id\":\"review\",\"type\":\"human_approval\",\"execution_context\":[],\"on_approve\":{\"transition\":\"done\"},\"on_rework\":{\"transition\":\"done\"}," + fields + "}", NodeModel.class);
            FlowModel flow = FlowModel.builder().startNodeId("review").failureNodeId("done")
                    .nodes(List.of(review, NodeModel.builder().id("done").type("terminal").executionContext(List.of()).build())).build();
            assertAssignmentError(validator.validate(flow), fields.contains("allowed_roles") ? "allowed_roles" : fields.contains("reviewers") ? "reviewers" : "assignee");
        }
    }

    @Test
    void approvalValidatorNormalizesValidAssignmentsAndAcceptsDefault() {
        NodeModel review = NodeModel.builder().id("review").type("human_approval")
                .assignee("product_owner").reviewers(List.of("dev", "qa")).executionContext(List.of())
                .handlers(humanApprovalHandlers("done", "done")).build();
        FlowModel flow = FlowModel.builder().startNodeId("review").failureNodeId("done")
                .nodes(List.of(review, NodeModel.builder().id("done").type("terminal").executionContext(List.of()).build())).build();
        Assertions.assertEquals(List.of(), validator.validate(flow));
        Assertions.assertEquals("PRODUCT_OWNER", review.getAssignee());
        Assertions.assertEquals(List.of("DEV", "QA"), review.getReviewers());
        review.setAssignee(null);
        review.setReviewers(null);
        Assertions.assertEquals(List.of(), validator.validate(flow));
        Assertions.assertNull(review.getAssignee());
    }

    private static void assertAssignmentError(List<String> errors, String field) {
        Assertions.assertTrue(errors.stream().anyMatch(error -> error.contains("review") && error.contains(field) && error.contains("value=")), errors.toString());
    }

    @Test
    void expectedMutationsRejectsRunScope() {
        FlowModel flow = flowWithExpectedMutation(PathRequirement.builder()
                .path("notes.md")
                .scope("run")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("expected_mutations only supports project scope")));
    }

    @Test
    void expectedMutationsAllowsProjectLiteralWithoutNodeId() {
        FlowModel flow = flowWithExpectedMutation(PathRequirement.builder()
                .path("notes.md")
                .scope("project")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void multirepositoryFlowRequiresAliasColonProjectPaths() {
        FlowModel flow = flowWithExpectedMutation(true, PathRequirement.builder()
                .path("src/App.java")
                .scope("project")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.contains("multirepository project path must use alias:path: src/App.java"));
    }

    @Test
    void singleRepositoryFlowRejectsAliasColonProjectPaths() {
        FlowModel flow = flowWithExpectedMutation(false, PathRequirement.builder()
                .path("backend:src/App.java")
                .scope("project")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.contains("single-repository project path must not use alias:path: backend:src/App.java"));
    }

    @Test
    void expectedMutationsRejectsNodeIdOnLiteralPath() {
        FlowModel flow = flowWithExpectedMutation(PathRequirement.builder()
                .path("notes.md")
                .scope("project")
                .nodeId("ai-propose")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("expected_mutations node_id is only allowed for glob paths")));
    }

    @Test
    void expectedMutationsAllowsProjectGlobWithNodeId() {
        FlowModel flow = flowWithExpectedMutation(PathRequirement.builder()
                .path("openspec/changes/*/tasks.md")
                .scope("project")
                .nodeId("ai-propose")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void expectedMutationsAllowsProjectGlobWithoutNodeId() {
        FlowModel flow = flowWithExpectedMutation(PathRequirement.builder()
                .path("openspec/changes/*/tasks.md")
                .scope("project")
                .required(true)
                .build());

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void subagentRefsAllowedForAiNodes() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .subagentRefs(List.of("reviewer@1.0"))
                .handlers(aiHandlers("done"))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void subagentRefsRejectedForCommandNodes() {
        NodeModel command = NodeModel.builder()
                .id("command")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .subagentRefs(List.of("reviewer@1.0"))
                .handlers(Map.of("on_success", hc("done")))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("command")
                .failureNodeId("done")
                .nodes(List.of(command, done))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("subagent_refs only allowed for AI nodes: command")));
    }

    @Test
    void mcpRefsRejectedForCommandNodes() {
        NodeModel command = NodeModel.builder()
                .id("command")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .mcpRefs(List.of("gitverse"))
                .handlers(Map.of("on_success", hc("done")))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("command")
                .failureNodeId("done")
                .nodes(List.of(command, done))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("mcp_refs only allowed for AI nodes: command")));
    }

    @Test
    void subagentRefsRejectedForTerminalNodes() {
        NodeModel terminal = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .subagentRefs(List.of("reviewer@1.0"))
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("done")
                .failureNodeId("done")
                .nodes(List.of(terminal))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("subagent_refs not allowed for terminal node: done")));
    }

    @Test
    void humanInputRequiresAtLeastOneModifiablePredecessorArtifact() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(false)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(humanInputHandlers("end", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("execution_context artifact_ref with modifiable=true")));
    }

    @Test
    void validHumanInputWithModifiableArtifactPassesValidation() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        Map<String, HandlerConfig> inputHandlers = new LinkedHashMap<>();
        inputHandlers.put("on_submit", hc("end"));
        inputHandlers.put("on_rework", hc("producer", 3));
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(inputHandlers)
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void humanInputRequiresOnReworkTransition() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        Map<String, HandlerConfig> inputHandlers = new LinkedHashMap<>();
        inputHandlers.put("on_submit", hc("end"));
        // no on_rework intentionally
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(inputHandlers)
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("human_input gate requires on_rework")));
    }

    @Test
    void humanInputRunArtifactRefRequiresNodeId() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("")
                                .build()
                ))
                .handlers(humanInputHandlers("end", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("requires node_id")));
    }

    @Test
    void humanInputProducedArtifactsMustMatchModifiableUpstreamArtifacts() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("answers.md").scope("run").required(true).build()
                ))
                .handlers(humanInputHandlers("end", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("missing required artifact from execution_context modifiable set")));
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("extra artifact not found in execution_context modifiable set")));
    }

    @Test
    void humanInputProducedArtifactsDetectsUpstreamCollisions() {
        NodeModel producerA = NodeModel.builder()
                .id("producer-a")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate A")
                .handlers(aiHandlers("input"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        Map<String, HandlerConfig> producerBHandlers = new LinkedHashMap<>();
        producerBHandlers.put("on_success", hc("input"));
        NodeModel producerB = NodeModel.builder()
                .id("producer-b")
                .type("command")
                .executionContext(List.of())
                .instruction("Generate B")
                .handlers(producerBHandlers)
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer-a")
                                .build(),
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer-b")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(humanInputHandlers("end", "producer-a"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer-a")
                .failureNodeId("end")
                .nodes(List.of(producerA, producerB, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("collision in execution_context modifiable artifacts")));
    }

    @Test
    void transferModeByValueIsAllowedOnlyForAiNodes() {
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("input.md")
                                .required(true)
                                .nodeId("src")
                                .transferMode("by_value")
                                .build()
                ))
                .handlers(humanApprovalHandlers("end", "src"))
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel src = NodeModel.builder()
                .id("src")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("generate")
                .handlers(aiHandlers("approval"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("input.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("src")
                .failureNodeId("end")
                .nodes(List.of(src, approval, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("supported only for ai nodes")));
    }

    @Test
    void producedArtifactsGlobInFileNameIsForbidden() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(aiHandlers("done"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("spec/*/*.md").scope("project").required(true).build()
                ))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("glob in file name is forbidden")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"step-summary.json", "./step-summary.json", "reports/../step-summary.json",
            "STEP-SUMMARY.JSON", "**/step-summary.json"})
    void producedArtifactsRejectsPathsTargetingTheAttemptSummary(String path) {
        FlowModel flow = flowWithExpectedMutation(null);
        flow.getNodes().getFirst().setProducedArtifacts(List.of(
                PathRequirement.builder().scope("run").path(path).required(true).build()));

        Assertions.assertEquals(List.of("produced_artifacts path conflicts with reserved run file step-summary.json: mutate -> "
                + path), validator.validate(flow));
    }

    @Test
    void producedArtifactsAllowsSummaryNameOutsideTheAttemptRoot() {
        FlowModel flow = flowWithExpectedMutation(null);
        flow.getNodes().getFirst().setProducedArtifacts(List.of(
                PathRequirement.builder().scope("project").path("step-summary.json").required(true).build(),
                PathRequirement.builder().scope("run").path("reports/step-summary.json").required(true).build(),
                PathRequirement.builder().scope("run").path("reports/**/step-summary.json").required(true).build(),
                PathRequirement.builder().scope("run").path("clarification/spec.md").required(true).build()));

        Assertions.assertEquals(List.of(), validator.validate(flow));
    }

    @Test
    void executionContextArtifactRefGlobInFileNameIsForbidden() {
        NodeModel source = NodeModel.builder()
                .id("source")
                .type("command")
                .instruction("generate")
                .handlers(Map.of("on_success", hc("consumer")))
                .executionContext(List.of())
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("spec/feature/tasks.md").scope("project").required(true).build()
                ))
                .build();
        NodeModel consumer = NodeModel.builder()
                .id("consumer")
                .type("ai")
                .routingType("static")
                .instruction("consume")
                .handlers(aiHandlers("done"))
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("project")
                                .path("spec/*/*.md")
                                .required(true)
                                .nodeId("source")
                                .build()
                ))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("source")
                .failureNodeId("done")
                .nodes(List.of(source, consumer, done))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("glob in file name is forbidden")));
    }

    @Test
    void reworkDiscardRequiresCheckpointEnabledTargetNode() {
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("generate")
                .handlers(aiHandlers("approval"))
                .build();
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(humanApprovalHandlers("end", "end"))
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end))
                .build();

        // Сохранение черновика проходит: иначе уже существующий флоу с такой целью нельзя
        // было бы даже сохранить, включая правку, которая его чинит.
        Assertions.assertTrue(validator.validate(flow).isEmpty(),
                "Expected no save-time errors but got: " + validator.validate(flow));
        // Терминальная нода не имеет checkpoint'а, откатываться некуда — публикация отбраковывается.
        List<String> publishErrors = validator.validateForPublish(flow);
        Assertions.assertTrue(
                publishErrors.stream().anyMatch((err) ->
                        err.contains("human_approval gate on_rework must target an ai or command node")),
                "Expected on_rework target kind error but got: " + publishErrors);
    }

    @Test
    void reworkDiscardToCheckpointedCommandTargetPassesValidation() {
        Map<String, HandlerConfig> executorHandlers = new LinkedHashMap<>();
        executorHandlers.put("on_success", hc("approval"));
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(executorHandlers)
                .build();
        Map<String, HandlerConfig> approvalHandlers = new LinkedHashMap<>();
        approvalHandlers.put("on_approve", hc("end"));
        approvalHandlers.put("on_rework", hc("executor"));
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(approvalHandlers)
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
        Assertions.assertTrue(validator.validateForPublish(flow).isEmpty(),
                "Expected no publish errors but got: " + validator.validateForPublish(flow));
    }

    @Test
    void humanApprovalReworkToTerminalFailsValidation() {
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("approval")))
                .build();
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(humanApprovalHandlers("end", "no-import"))
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        NodeModel noImport = NodeModel.builder()
                .id("no-import")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end, noImport))
                .build();

        Assertions.assertTrue(validator.validate(flow).isEmpty(),
                "Expected no save-time errors but got: " + validator.validate(flow));
        List<String> publishErrors = validator.validateForPublish(flow);
        Assertions.assertTrue(
                publishErrors.stream().anyMatch((err) ->
                        err.contains("human_approval gate on_rework must target an ai or command node")
                                && err.contains("approval -> no-import")),
                "Expected on_rework target kind error but got: " + publishErrors);
    }

    @Test
    void humanInputReworkToGateFailsValidation() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("input")))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Fill the form")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .build()))
                .handlers(humanInputHandlers("approval", "approval"))
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(humanApprovalHandlers("end", "producer"))
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, approval, end))
                .build();

        List<String> publishErrors = validator.validateForPublish(flow);
        Assertions.assertTrue(
                publishErrors.stream().anyMatch((err) ->
                        err.contains("human_input gate on_rework must target an ai or command node")),
                "Expected on_rework target kind error but got: " + publishErrors);
    }

    @Test
    void humanInputWithoutPredecessorsCannotBeSubmitted() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("end"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of())
                .handlers(humanInputHandlers("producer", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("input")
                .failureNodeId("end")
                .nodes(List.of(input, producer, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(
                errors.stream().anyMatch((err) -> err.contains("human_input without predecessor nodes cannot be submitted at runtime: input")),
                "Expected no-predecessor runtime error but got: " + errors);

    }

    @Test
    void humanInputWithoutPredecessorsEmptyArtifactContractIsStillRejected() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("end"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(false)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of())
                .handlers(humanInputHandlers("producer", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("input")
                .failureNodeId("end")
                .nodes(List.of(input, producer, end))
                .build();

        // validate() — общий прогон при сохранении; validateForPublish() — только
        // дополнительные publish-only проверки (on_rework-цели) и эту ошибку не повторяет.
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(
                errors.stream().anyMatch((err) -> err.contains("human_input without predecessor nodes cannot be submitted at runtime: input")),
                "Expected no-predecessor runtime error even for empty artifact contract but got: " + errors);
    }

    @Test
    void humanInputWithoutPredecessorsRejectsProducedArtifacts() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate questions")
                .handlers(aiHandlers("end"))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Review and edit")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(false)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(humanInputHandlers("producer", "producer"))
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("input")
                .failureNodeId("end")
                .nodes(List.of(input, producer, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(
                errors.stream().anyMatch((err) -> err.contains("human_input without predecessor nodes cannot be submitted at runtime: input")),
                "Expected no-predecessor runtime error but got: " + errors);

    }

    @Test
    void humanApprovalCustomHandlerTransitionTargetIsValidated() {
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("approval")))
                .build();
        Map<String, HandlerConfig> approvalHandlers = new LinkedHashMap<>();
        approvalHandlers.put("on_approve", hc("end"));
        approvalHandlers.put("on_rework", hc("executor"));
        approvalHandlers.put("on_escalate", hc("ghost"));
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(approvalHandlers)
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(
                errors.stream().anyMatch((err) ->
                        err.contains("Transition target not found for on_escalate on node: approval -> ghost")),
                "Expected custom handler transition target error but got: " + errors);
    }

    @Test
    void gateNonHandlerObjectKeysDoNotBlockValidation() {
        // Схемы гейтов толерантны (additionalProperties:true): объектные ключи без
        // префикса on_ — расширительные поля (метаданные/будущие поля сервера),
        // а не переходы. Валидация целей должна их игнорировать, иначе флоу
        // с таким полем станет невозможно сохранить.
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("approval")))
                .build();
        Map<String, HandlerConfig> approvalHandlers = new LinkedHashMap<>();
        approvalHandlers.put("on_approve", hc("end"));
        approvalHandlers.put("on_rework", hc("executor"));
        approvalHandlers.put("sla_policy", hc(null));
        approvalHandlers.put("notification", hc("some-channel-that-is-not-a-node"));
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(approvalHandlers)
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().noneMatch((err) -> err.contains("sla_policy")
                        || err.contains("notification")),
                "Non-handler object keys must not produce transition errors but got: " + errors);
    }

    @Test
    void humanApprovalCustomHandlerTransitionToExistingNodePasses() {
        NodeModel executor = NodeModel.builder()
                .id("executor")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("approval")))
                .build();
        Map<String, HandlerConfig> approvalHandlers = new LinkedHashMap<>();
        approvalHandlers.put("on_approve", hc("end"));
        approvalHandlers.put("on_rework", hc("executor"));
        approvalHandlers.put("on_escalate", hc("end"));
        NodeModel approval = NodeModel.builder()
                .id("approval")
                .type("human_approval")
                .executionContext(List.of())
                .handlers(approvalHandlers)
                .producedArtifacts(List.of())
                .expectedMutations(List.of())
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("executor")
                .failureNodeId("end")
                .nodes(List.of(executor, approval, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
        Assertions.assertTrue(validator.validateForPublish(flow).isEmpty(),
                "Expected no publish errors but got: " + validator.validateForPublish(flow));
    }

    @Test
    void humanInputCustomHandlerTransitionTargetIsValidated() {
        NodeModel producer = NodeModel.builder()
                .id("producer")
                .type("command")
                .executionContext(List.of())
                .instruction("echo ok")
                .handlers(Map.of("on_success", hc("input")))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).modifiable(false).build()
                ))
                .build();
        Map<String, HandlerConfig> inputHandlers = new LinkedHashMap<>();
        inputHandlers.put("on_submit", hc("end"));
        inputHandlers.put("on_rework", hc("producer"));
        inputHandlers.put("on_skip", hc("ghost"));
        NodeModel input = NodeModel.builder()
                .id("input")
                .type("human_input")
                .instruction("Fill the form")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .type("artifact_ref")
                                .scope("run")
                                .path("questions.md")
                                .required(true)
                                .modifiable(true)
                                .nodeId("producer")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder().path("questions.md").scope("run").required(true).build()
                ))
                .handlers(inputHandlers)
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("producer")
                .failureNodeId("end")
                .nodes(List.of(producer, input, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(
                errors.stream().anyMatch((err) ->
                        err.contains("Transition target not found for on_skip on node: input -> ghost")),
                "Expected custom handler transition target error but got: " + errors);
    }

    @Test
    void cyclicEdgeWithoutMaxLoopCountFailsValidation() {
        NodeModel writer = NodeModel.builder()
                .id("writer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("write")
                .handlers(aiHandlers("critic"))
                .build();
        Map<String, HandlerConfig> criticHandlers = new LinkedHashMap<>();
        criticHandlers.put("on_rework", hc("writer"));  // cyclic, no max_loop_count
        criticHandlers.put("on_approve", hc("end"));
        NodeModel critic = NodeModel.builder()
                .id("critic")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("review")
                .handlers(criticHandlers)
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();

        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("writer")
                .failureNodeId("end")
                .nodes(List.of(writer, critic, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("max_loop_count is required")));
    }

    @Test
    void cyclicEdgeWithMaxLoopCountPassesValidation() {
        NodeModel writer = NodeModel.builder()
                .id("writer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("write")
                .handlers(aiHandlers("critic"))
                .build();
        Map<String, HandlerConfig> criticHandlers = new LinkedHashMap<>();
        criticHandlers.put("on_rework", HandlerConfig.builder()
                .transition("writer")
                .maxLoopCount(3)
                .keepChanges(true)
                .sessionPolicy("resume_previous_session")
                .build());  // cyclic, has max_loop_count
        criticHandlers.put("on_approve", hc("end"));
        NodeModel critic = NodeModel.builder()
                .id("critic")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("review")
                .handlers(criticHandlers)
                .build();
        NodeModel end = NodeModel.builder()
                .id("end")
                .type("terminal")
                .executionContext(List.of())
                .build();

        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("writer")
                .failureNodeId("end")
                .nodes(List.of(writer, critic, end))
                .build();

        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void nonCyclicCustomHandlerRejectsReentryPolicyFields() {
        Map<String, HandlerConfig> routeHandlers = new LinkedHashMap<>();
        routeHandlers.put("on_present", HandlerConfig.builder()
                .transition("present")
                .maxLoopCount(10)
                .keepChanges(true)
                .sessionPolicy("new_session")
                .build());
        NodeModel route = NodeModel.builder()
                .id("route")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("route")
                .handlers(routeHandlers)
                .build();
        NodeModel present = NodeModel.builder()
                .id("present")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("route")
                .failureNodeId("present")
                .nodes(List.of(route, present))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("max_loop_count is allowed only for cyclic transition on_present")));
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("keep_changes is allowed only for cyclic transition on_present")));
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("session_policy is allowed only for cyclic transition on_present")));
    }

    @Test
    void cyclicCustomHandlerAllowsReentryPolicyFields() {
        NodeModel writer = NodeModel.builder()
                .id("writer")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("write")
                .handlers(aiHandlers("route"))
                .build();
        Map<String, HandlerConfig> routeHandlers = new LinkedHashMap<>();
        routeHandlers.put("on_bad_spec", HandlerConfig.builder()
                .transition("writer")
                .maxLoopCount(10)
                .keepChanges(true)
                .sessionPolicy("new_session")
                .build());
        routeHandlers.put("on_present", hc("done"));
        NodeModel route = NodeModel.builder()
                .id("route")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("route")
                .handlers(routeHandlers)
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("writer")
                .failureNodeId("done")
                .nodes(List.of(writer, route, done))
                .build();

        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void aiRetryPolicyWithValidShapePassesValidation() {
        ObjectNode retryPolicy = JsonNodeFactory.instance.objectNode();
        retryPolicy.put("attempts", 2);
        ArrayNode onErrors = retryPolicy.putArray("on_errors");
        onErrors.add("AGENT_EXECUTION_FAILED");
        onErrors.add("AGENT_SESSION_RESUME_FAILED");

        FlowModel flow = aiFlowWithRetryPolicy(retryPolicy);
        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void aiRetryPolicyRequiresAttempts() {
        ObjectNode retryPolicy = JsonNodeFactory.instance.objectNode();
        retryPolicy.putArray("on_errors").add("AGENT_EXECUTION_FAILED");

        FlowModel flow = aiFlowWithRetryPolicy(retryPolicy);
        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("retry_policy.attempts must be >= 1")));
    }

    @Test
    void aiRetryPolicyRequiresNonEmptyOnErrors() {
        ObjectNode retryPolicy = JsonNodeFactory.instance.objectNode();
        retryPolicy.put("attempts", 2);
        retryPolicy.putArray("on_errors");

        FlowModel flow = aiFlowWithRetryPolicy(retryPolicy);
        List<String> errors = validator.validate(flow);

        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("retry_policy.on_errors must be a non-empty array")));
    }

    @Test
    void failureNodeIdIsRequired() {
        NodeModel terminal = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("done")
                .nodes(List.of(terminal))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("failure_node_id is required")));
    }

    @Test
    void failureNodeIdMustBeTerminal() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(aiHandlers("done"))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("ai")
                .nodes(List.of(ai, done))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("failure_node_id must reference a terminal node")));
    }

    @Test
    void separateFailureTerminalIsReachableThroughImplicitFailure() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .instruction("Create a file")
                .executionContext(List.of())
                .handlers(aiHandlers("done"))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        NodeModel failed = NodeModel.builder()
                .id("failed")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("failed")
                .nodes(List.of(ai, done, failed))
                .build();

        Assertions.assertEquals(List.of(), validator.validate(flow));

        NodeModel orphan = NodeModel.builder()
                .id("orphan")
                .type("terminal")
                .executionContext(List.of())
                .build();
        flow.setNodes(List.of(ai, done, failed, orphan));
        Assertions.assertTrue(validator.validate(flow).contains("Unreachable node: orphan"));
    }

    @Test
    void aiStaticRequiresOnSuccess() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(Map.of("on_failure", hc("fail")))
                .build();
        NodeModel fail = NodeModel.builder()
                .id("fail")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("fail")
                .nodes(List.of(ai, fail))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("AI static node requires on_success")));
    }

    @Test
    void aiStaticForbidsExtraHandlers() {
        Map<String, HandlerConfig> handlers = new LinkedHashMap<>();
        handlers.put("on_success", hc("done"));
        handlers.put("on_rework", hc("done"));
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(handlers)
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("AI static node must contain exactly one handler on_success")));
    }

    @Test
    void aiStaticForbidsOnFailureHandler() {
        Map<String, HandlerConfig> handlers = new LinkedHashMap<>();
        handlers.put("on_success", hc("done"));
        handlers.put("on_failure", hc("done"));
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(handlers)
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("AI static node must contain exactly one handler on_success")));
    }

    @Test
    void aiDynamicAllowsOnSuccessWhenRouteHandlersExist() {
        Map<String, HandlerConfig> handlers = new LinkedHashMap<>();
        handlers.put("on_success", hc("done"));
        handlers.put("on_rework", HandlerConfig.builder()
                .transition("done")
                .keepChanges(true)
                .sessionPolicy("new_session")
                .build());
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(handlers)
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.isEmpty(), "Expected no validation errors but got: " + errors);
    }

    @Test
    void aiDynamicRequiresCustomHandler() {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("dynamic")
                .executionContext(List.of())
                .instruction("Do work")
                .handlers(Map.of("on_failure", hc("done")))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        FlowModel flow = FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();
        List<String> errors = validator.validate(flow);
        Assertions.assertTrue(errors.stream().anyMatch((err) -> err.contains("AI dynamic node requires at least one route handler")));
    }

    private FlowModel aiFlowWithRetryPolicy(ObjectNode retryPolicy) {
        NodeModel ai = NodeModel.builder()
                .id("ai")
                .type("ai")
                .routingType("static")
                .executionContext(List.of())
                .instruction("Generate output")
                .retryPolicy(retryPolicy)
                .handlers(aiHandlers("done"))
                .build();
        NodeModel done = NodeModel.builder()
                .id("done")
                .type("terminal")
                .executionContext(List.of())
                .build();
        return FlowModel.builder()
                .id("f")
                .version("1.0")
                .canonicalName("f@1.0")
                .title("flow")
                .startNodeId("ai")
                .failureNodeId("done")
                .nodes(List.of(ai, done))
                .build();
    }
}
