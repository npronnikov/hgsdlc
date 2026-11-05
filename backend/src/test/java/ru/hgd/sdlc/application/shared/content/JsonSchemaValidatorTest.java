package ru.hgd.sdlc.application.shared.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonSchemaValidatorTest {

    private final JsonSchemaValidator validator = new JsonSchemaValidator(new ObjectMapper());

    @Test
    void returnsAllSchemaViolationsOrderedByPathInsteadOfFirstOnly() {
        // Пустой объект: нарушены все required-поля схемы — каждая ошибка должна быть видно.
        var document = new ObjectMapper().createObjectNode();

        ValidationException ex = assertThrows(ValidationException.class,
                () -> validator.validate(document, "schemas/flow.schema.json", "/flow_yaml"));

        var violations = ex.getViolations();
        assertTrue(violations.size() > 1, "all independent required violations must be reported");
        assertTrue(violations.stream().allMatch(v -> ViolationCodes.REQUIRED.equals(v.code())));
        String first = violations.get(0).path();
        for (int i = 1; i < violations.size(); i++) {
            assertTrue(first.compareTo(violations.get(i).path()) <= 0, "violations must be ordered by path");
            first = violations.get(i).path();
        }
        assertTrue(violations.stream().anyMatch(v -> v.path().equals("/flow_yaml/canonical_name")));
        assertTrue(violations.stream().anyMatch(v -> v.path().equals("/flow_yaml/start_node_id")));
        assertFalse(ex.isViolationsTruncated());
    }

    @Test
    void typedViolationsCarryExpectedTypeAndPath() {
        var mapper = new ObjectMapper();
        var document = mapper.createObjectNode();
        document.put("id", "flow");
        document.put("version", "1.0");
        document.put("canonical_name", "flow@1.0");
        document.put("title", "t");
        document.put("start_node_id", "a");
        document.put("failure_node_id", "b");
        document.put("nodes", "not-an-array");

        ValidationException ex = assertThrows(ValidationException.class,
                () -> validator.validate(document, "schemas/flow.schema.json", "/flow_yaml"));

        var violation = ex.getViolations().stream()
                .filter(v -> v.path().equals("/flow_yaml/nodes"))
                .findFirst().orElseThrow();
        assertEquals(ViolationCodes.INVALID_TYPE, violation.code());
        assertEquals("array", violation.params().get("expected_type"));
    }

    @Test
    void schemaPathConvertsToRfc6901Pointer() {
        assertEquals("", JsonSchemaValidator.schemaPathToJsonPointer("$"));
        assertEquals("/nodes", JsonSchemaValidator.schemaPathToJsonPointer("$.nodes"));
        assertEquals("/nodes/0/id", JsonSchemaValidator.schemaPathToJsonPointer("$.nodes[0].id"));
        assertEquals("/nodes/0/a-b", JsonSchemaValidator.schemaPathToJsonPointer("$.nodes[0]['a-b']"));
    }

    @Test
    void validDocumentPasses() {
        var mapper = new ObjectMapper();
        var document = mapper.createObjectNode();
        document.put("id", "skill");
        document.put("version", "1.0");
        document.put("canonical_name", "skill@1.0");
        document.put("name", "Skill");
        document.put("description", "desc");

        validator.validate(document, "schemas/skill.schema.json");
    }
}
