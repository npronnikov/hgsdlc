package ru.hgd.sdlc.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class QwenCommandNodeTemplateDemoFlowTest {

    private static FlowYamlParser parser;
    private static ObjectMapper objectMapper;

    @BeforeAll
    static void setUp() {
        objectMapper = new ObjectMapper();
        parser = new FlowYamlParser(new JsonSchemaValidator(objectMapper));
    }

    @Test
    void qwenCommandNodeTemplateDemoFlowParses() throws IOException {
        FlowModel model = loadFlow();

        Assertions.assertEquals("qwen-command-node-template-demo", model.getId());
        Assertions.assertEquals("qwen-command-node-template-demo@1.0", model.getCanonicalName());
        Assertions.assertEquals("command-render-run-env", model.getStartNodeId());
        Assertions.assertEquals(4, model.getNodes().size());
        Assertions.assertEquals("command", model.getNodes().get(0).getType());
        Assertions.assertEquals("command", model.getNodes().get(1).getType());
        Assertions.assertEquals("command", model.getNodes().get(2).getType());
        Assertions.assertEquals("terminal", model.getNodes().get(3).getType());
    }

    @Test
    void commandNodeInstructionsRenderValidStepSummaryJson() throws Exception {
        FlowModel model = loadFlow();
        InstructionTemplateRenderer renderer = new InstructionTemplateRenderer();
        List<NodeModel> nodes = model.getNodes();

        JsonNode firstSummary = renderStepSummary(
                renderer,
                nodes.get(0).getInstruction(),
                Map.of(
                        "run", Map.of(
                                "flow", "qwen-command-node-template-demo@1.0",
                                "feature_request", "hi",
                                "target_branch", "logos",
                                "created_by", "admin"
                        ),
                        "env", Map.of("demo_label", "demo"),
                        "step", Map.of()
                )
        );
        Assertions.assertEquals("hi", firstSummary.get("rendered_feature_request").asText());
        Assertions.assertEquals("demo", firstSummary.get("rendered_env_label").asText());

        JsonNode secondSummary = renderStepSummary(
                renderer,
                nodes.get(1).getInstruction(),
                Map.of(
                        "run", Map.of(),
                        "env", Map.of(),
                        "step", Map.of(
                                "command-render-run-env", Map.of(
                                        "demo_title", "Run and env template rendering",
                                        "rendered_feature_request", "hi",
                                        "rendered_env_label", "demo"
                                )
                        )
                )
        );
        Assertions.assertTrue(secondSummary.get("composed_message").asText().contains("Feature 'hi' tagged as 'demo'"));

        JsonNode thirdSummary = renderStepSummary(
                renderer,
                nodes.get(2).getInstruction(),
                Map.of(
                        "run", Map.of(),
                        "env", Map.of("expected_route", "show_success"),
                        "step", Map.of(
                                "command-render-step", Map.of(
                                        "composed_message", "Feature 'hi' tagged as 'demo'"
                                )
                        )
                )
        );
        Assertions.assertEquals("show_success", thirdSummary.get("route").asText());
        Assertions.assertEquals("show_success", thirdSummary.get("selected_route").asText());
    }

    private FlowModel loadFlow() throws IOException {
        String yaml = Files.readString(Path.of(
                "../docs/aidlc/flows/qwen-command-node-template-demo/1.0/FLOW.yaml"
        ));
        return parser.parse(yaml);
    }

    private JsonNode renderStepSummary(
            InstructionTemplateRenderer renderer,
            String instruction,
            Map<String, Object> model
    ) throws Exception {
        String rendered = renderer.renderInstruction(instruction, model);
        int markerIdx = rendered.indexOf("STEP_SUMMARY:");
        Assertions.assertTrue(markerIdx >= 0, "Rendered instruction must contain STEP_SUMMARY marker");
        String afterMarker = rendered.substring(markerIdx);
        int heredocIdx = afterMarker.indexOf("cat <<'EOF'");
        Assertions.assertTrue(heredocIdx >= 0, "Rendered instruction must contain JSON heredoc after STEP_SUMMARY");
        String afterHeredoc = afterMarker.substring(heredocIdx + "cat <<'EOF'".length()).trim();
        int endIdx = afterHeredoc.indexOf("\nEOF");
        Assertions.assertTrue(endIdx >= 0, "Rendered instruction must contain heredoc terminator");
        String json = afterHeredoc.substring(0, endIdx).trim();
        return objectMapper.readTree(json);
    }
}
