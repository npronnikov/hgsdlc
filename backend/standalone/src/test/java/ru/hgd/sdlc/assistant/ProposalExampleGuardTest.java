package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Regression guard for the assistant-proposal example embedded in {@code
 * assistant/skills/proposals.md}. The example teaches the agent the JSON shape of
 * a {@code flow_edit} block — if its YAML payload drifts back to the legacy
 * {@code kind:} discriminator (the FlowYamlParser only accepts {@code type:}),
 * every copied proposal produces a flow the platform cannot save. Extracts the
 * first {@code assistant-proposal} example, parses its {@code payload.yaml} as
 * a flow and pins the node discriminator contract. No Spring context.
 */
class ProposalExampleGuardTest {

    // The example fence is indented inside a markdown list item, hence the leading \s*.
    private static final Pattern PROPOSAL_BLOCK = Pattern.compile(
            "(?m)^\\s*```assistant-proposal\\s*\\n\\s*(\\{.*?})\\s*\\n\\s*```", Pattern.DOTALL);

    @Test
    void proposalExampleUsesTypeDiscriminator() throws IOException {
        String markdown = readSkill("proposals.md");
        Matcher matcher = PROPOSAL_BLOCK.matcher(markdown);
        Assertions.assertTrue(matcher.find(), "proposals.md must contain a fenced assistant-proposal example");

        Map<String, Object> block = parseJson(matcher.group(1));
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) block.get("payload");
        Assertions.assertNotNull(payload.get("yaml"), "payload.yaml must be present");
        String yamlText = payload.get("yaml").toString();

        var parser = new FlowYamlParser(new JsonSchemaValidator(new ObjectMapper()));
        var flow = parser.parse(yamlText);
        var validator = new FlowValidator(CatalogTextLength.CODE_POINTS);
        Assertions.assertEquals(List.of(), validator.validate(flow));
        Assertions.assertEquals(List.of(), validator.validateForPublish(flow));

        List<Map<String, Object>> nodes = yamlNodes(yamlText);
        Assertions.assertFalse(nodes.isEmpty(), "payload.yaml must contain nodes");
        for (Map<String, Object> node : nodes) {
            Assertions.assertTrue(node.containsKey("type"),
                    "proposal example node must use the `type` discriminator, got keys: " + node.keySet());
            for (String legacy : List.of("kind", "executor_kind", "gate_kind")) {
                Assertions.assertFalse(node.containsKey(legacy),
                        "proposal example must not use legacy `" + legacy + "` (FlowYamlParser rejects it)");
            }
        }
    }

    private static List<Map<String, Object>> yamlNodes(String yamlText) {
        Map<String, Object> doc = new Yaml().load(yamlText);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) doc.get("nodes");
        return nodes == null ? List.of() : nodes;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJson(String json) {
        try {
            return new ObjectMapper().readValue(json, Map.class);
        } catch (IOException ex) {
            throw new AssertionError("proposal example is not valid JSON: " + ex.getMessage(), ex);
        }
    }

    private static String readSkill(String name) throws IOException {
        try (InputStream in = ProposalExampleGuardTest.class.getResourceAsStream("/assistant/skills/" + name)) {
            Assertions.assertNotNull(in, "skill not on classpath: assistant/skills/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
