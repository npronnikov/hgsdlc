package ru.hgd.sdlc.application.catalog.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.service.FlowEnvironmentService;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.*;

class FlowEnvFieldsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FlowYamlParser parser = new FlowYamlParser(new JsonSchemaValidator(json));
    private final String yaml = """
            id: env-example
            version: '1.1'
            canonical_name: env-example@1.1
            title: Environment fields
            start_node_id: work
            failure_node_id: done
            nodes:
              - id: work
                type: ai
                title: Work
                execution_context: []
                routing_type: static
                instruction: 'Read ${env.ticket_number}'
                on_success: {transition: done}
              - id: done
                type: terminal
                title: Done
                execution_context: []
            """;
    private final String declarations = """
            env_fields:
              - key: ticket_number
                title: Номер тикета
                hint: Например, PROJ-123
              - key: unused
                title: Неиспользуемое поле
            """;

    @Test
    void preservesDeclaredInputsInSnapshotWithoutInferringTemplateReferences() throws Exception {
        FlowModel flow = parser.parse(yaml + declarations);
        assertTrue(new FlowValidator(CatalogTextLength.CODE_POINTS).validate(flow).isEmpty());
        var environment = new FlowEnvironmentService();
        assertTrue(environment.collectRequiredEnvVars(parser.parse(yaml)).isEmpty());
        assertEquals(java.util.Set.of("ticket_number", "unused"), environment.collectRequiredEnvVars(flow));
        assertEquals(java.util.Map.of("unused", "value"), environment.declaredValues(flow,
                java.util.Map.of("unused", "value", "UNDECLARED", "ignored")));
        assertTrue(environment.declaredValues(flow, java.util.Map.of("ticket_number", " ")).isEmpty());
        String snapshot = json.writeValueAsString(flow);
        flow.setEnvFields(null);
        FlowModel restored = json.readValue(snapshot, FlowModel.class);
        assertEquals("Номер тикета", restored.getEnvFields().getFirst().title());
        assertEquals("Например, PROJ-123", restored.getEnvFields().getFirst().hint());
        FlowModel previousSnapshot = json.readValue(snapshot.replace("\"hint\"", "\"description\""), FlowModel.class);
        assertEquals(restored.getEnvFields(), previousSnapshot.getEnvFields());
        assertFalse(json.readTree(json.writeValueAsString(previousSnapshot)).path("env_fields").get(0).has("description"));
        assertTrue(json.readTree(snapshot).has("env_fields"));
        assertFalse(json.readTree(json.writeValueAsString(parser.parse(yaml))).has("env_fields"));
    }

    @Test
    void rejectsInvalidDeclarationsAndDuplicateKeys() {
        for (String invalid : new String[] {
                "env_fields: {ticket_number: Title}",
                "env_fields: [{key: ticket_number}]",
                "env_fields: [{key: ' ', title: Title}]",
                "env_fields: [{key: ticket_number, title: ' '}]",
                "env_fields: [{key: ticket_number, title: Title, hint: 123}]",
                "env_fields: [{key: ticket_number, title: Title, value: ignored}]"
        }) {
            assertThrows(ValidationException.class, () -> parser.parse(yaml + invalid), invalid);
        }
        FlowModel duplicate = parser.parse(yaml + declarations.replace("key: unused", "key: ticket_number"));
        assertTrue(new FlowValidator(CatalogTextLength.CODE_POINTS).validate(duplicate)
                .contains("Duplicate env_fields key: ticket_number"));
    }
}
