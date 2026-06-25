package ru.hgd.sdlc.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

class QwenCommandNodeTemplateDemoFlowTest {

    private static FlowYamlParser parser;

    @BeforeAll
    static void setUp() {
        parser = new FlowYamlParser(new JsonSchemaValidator(new ObjectMapper()));
    }

    @Test
    void qwenCommandNodeTemplateDemoFlowParses() throws IOException {
        String yaml = Files.readString(Path.of(
                "../docs/aidlc/flows/qwen-command-node-template-demo/1.0/FLOW.yaml"
        ));

        FlowModel model = parser.parse(yaml);

        Assertions.assertEquals("qwen-command-node-template-demo", model.getId());
        Assertions.assertEquals("qwen-command-node-template-demo@1.0", model.getCanonicalName());
        Assertions.assertEquals("command-render-run-env", model.getStartNodeId());
        Assertions.assertEquals(4, model.getNodes().size());
        Assertions.assertEquals("command", model.getNodes().get(0).getType());
        Assertions.assertEquals("command", model.getNodes().get(1).getType());
        Assertions.assertEquals("command", model.getNodes().get(2).getType());
        Assertions.assertEquals("terminal", model.getNodes().get(3).getType());
    }
}
