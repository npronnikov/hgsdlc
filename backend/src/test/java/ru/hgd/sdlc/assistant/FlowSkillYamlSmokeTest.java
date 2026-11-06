package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.FlowValidator;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Regression guard for the canonical flow-YAML example embedded in the
 * {@code assistant/skills/flow-yaml.md} assistant skill. The example is the
 * copy-paste source the assistant hands to users — if it rots against the
 * JSON-schema or {@link FlowYamlParser}, every user who copies it gets a broken
 * flow. This test extracts the first fenced {@code ```yaml} block from the skill
 * file and parses it end-to-end, so a schema/validator change that breaks the
 * example fails the build.
 *
 * <p>Lives in the assistant package (it guards an assistant skill artifact) but
 * reuses the production {@link FlowYamlParser} — no Spring context.
 */
class FlowSkillYamlSmokeTest {

    private static FlowYamlParser parser;
    private static FlowValidator validator;

    @BeforeAll
    static void setUp() {
        parser = new FlowYamlParser(new JsonSchemaValidator(new ObjectMapper()));
        validator = new FlowValidator(CatalogTextLength.CODE_POINTS);
    }

    @Test
    void canonicalExampleInFlowYamlSkillIsValidatorGreen() throws IOException {
        String yaml = extractFirstFencedYaml(readSkill("flow-yaml.md"));
        Assertions.assertFalse(yaml.isBlank(), "flow-yaml.md must contain a fenced ```yaml example");

        FlowModel model = Assertions.assertDoesNotThrow(
                () -> parser.parse(yaml),
                "canonical example in assistant/skills/flow-yaml.md must parse + pass schema/validator"
        );

        // Парсер проверяет только схему. Без FlowValidator «validator-green» в названии теста
        // было неправдой: канонический пример с on_rework в terminal проходил парсинг и уезжал
        // в доку как эталон, который сам же валидатор отбраковывает.
        Assertions.assertEquals(
                List.of(), validator.validate(model),
                "canonical example must be clean for FlowValidator.validate");
        Assertions.assertEquals(
                List.of(), validator.validateForPublish(model),
                "canonical example must be publishable (FlowValidator.validateForPublish)");

        Assertions.assertEquals("example-flow@0.1", model.getCanonicalName());
        Assertions.assertEquals(5, model.getNodes().size(), "expected all 5 nodes: " + nodeIds(model));

        Set<String> kinds = model.getNodes().stream().map(NodeModel::getType).collect(Collectors.toSet());
        Assertions.assertEquals(
                Set.of("ai", "command", "human_approval", "human_input", "terminal"),
                kinds,
                "canonical example must demonstrate all 5 node kinds, got: " + kinds
        );
    }

    private static String readSkill(String name) throws IOException {
        try (InputStream in = FlowSkillYamlSmokeTest.class.getResourceAsStream("/assistant/skills/" + name)) {
            Assertions.assertNotNull(in, "skill not on classpath: assistant/skills/" + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** First {@code ```yaml ... ```} fenced block in the markdown body. */
    private static String extractFirstFencedYaml(String markdown) {
        String marker = "```yaml";
        int start = markdown.indexOf(marker);
        Assertions.assertTrue(start >= 0, "no ```yaml fence in flow-yaml.md");
        int bodyStart = start + marker.length();
        int end = markdown.indexOf("```", bodyStart);
        Assertions.assertTrue(end > bodyStart, "unterminated ```yaml fence in flow-yaml.md");
        return markdown.substring(bodyStart, end);
    }

    private static Set<String> nodeIds(FlowModel model) {
        return model.getNodes().stream().map(NodeModel::getId).collect(Collectors.toSet());
    }
}
