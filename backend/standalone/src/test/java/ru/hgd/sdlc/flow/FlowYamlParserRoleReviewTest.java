package ru.hgd.sdlc.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.shared.ValidationException;
import static org.junit.jupiter.api.Assertions.*;

class FlowYamlParserRoleReviewTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final FlowYamlParser parser = new FlowYamlParser(new JsonSchemaValidator(mapper));

    private String yaml(String fields) {
        return """
                id: review-flow
                version: "1.0"
                canonical_name: review-flow@1.0
                title: Review flow
                start_node_id: review
                failure_node_id: done
                nodes:
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    on_approve: {transition: done}
                    on_rework: {transition: done}
                """ + fields.indent(4) + """
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """;
    }

    @Test
    void missingFieldsKeepAssigneeAbsentForEffectiveDefault() {
        var node = mapper.valueToTree(parser.parse(yaml("")).getNodes().getFirst());
        assertTrue(node.path("assignee").isMissingNode() || node.path("assignee").isNull());
    }

    @Test
    void rolesNormalizeBeforeMapping() {
        var node = mapper.valueToTree(parser.parse(yaml("assignee: product_owner\nreviewers: [dev, qa]")).getNodes().getFirst());
        assertEquals("PRODUCT_OWNER", node.path("assignee").asText());
        assertEquals("[\"DEV\",\"QA\"]", node.path("reviewers").toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PRODUCT_OWNER", "TEAM_MEMBER", "DEV", "QA", "SA"})
    void acceptsEveryTeamRole(String role) {
        var node = mapper.valueToTree(parser.parse(yaml("assignee: " + role)).getNodes().getFirst());
        assertEquals(role, node.path("assignee").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"allowedRoles: null", "allowedRoles: [DEV]", "allowed_roles: null", "allowed_roles: []", "allowed_roles: [TEAM_MEMBER]", "allowed_roles: DEV",
            "assignee: null", "assignee: ''", "assignee: []", "assignee: ADMIN", "assignee: FLOW_CONFIGURATOR", "assignee: unknown", "assignee: TECH_APPROVER",
            "reviewers: null", "reviewers: []", "reviewers: QA", "reviewers: [null]", "reviewers: ['']", "reviewers: [ADMIN]", "reviewers: [unknown]", "reviewers: [qa, QA]",
            "reviewers: [team_member]", "assignee: DEV\nreviewers: [tech_approver]", "assignee: dev\nreviewers: [DEV]"})
    void rejectsInvalidRawFieldWithNodeFieldValue(String fields) {
        var ex = assertThrows(ValidationException.class, () -> parser.parse(yaml(fields)));
        String field = fields.contains("reviewers:") ? "reviewers" : fields.split(":")[0];
        assertTrue(ex.getMessage().contains("review"), ex.getMessage());
        assertTrue(ex.getMessage().contains(field), ex.getMessage());
        assertTrue(ex.getMessage().contains("value="), ex.getMessage());
    }

    private String inputYaml(String fields) {
        return yaml(fields).replace("type: human_approval", "type: human_input")
                .replace("on_approve:", "on_submit:").replaceFirst("execution_context: \\[\\]", "instruction: Input\n    execution_context: [{type: artifact_ref, required: true, scope: run, path: input.md, node_id: done, modifiable: true}]");
    }

    @Test
    void humanInputAllowedRolesRemainSupported() {
        NodeModel node = parser.parse(inputYaml("allowed_roles: [PRODUCT_OWNER]")).getNodes().getFirst();
        assertEquals(java.util.List.of("PRODUCT_OWNER"), node.getAllowedRoles());
    }

    @Test
    void inputRolesNormalizeCanonicalAndLegacyValuesOnBackend() {
        var node = parser.parse(inputYaml("allowed_roles: [dev, QA, admin, TECH_APPROVER]")).getNodes().getFirst();
        assertEquals(java.util.List.of("DEV", "QA", "ADMIN", "TEAM_MEMBER"), node.getAllowedRoles());
    }

    @ParameterizedTest
    @ValueSource(strings = {"[UNKNOWN_ROLE]", "[42]", "[null]", "['']", "[{}]"})
    void unknownAndMalformedInputRolesReturnNodeFieldValueError(String value) {
        var error = assertThrows(ValidationException.class, () -> parser.parse(inputYaml("allowed_roles: " + value)));
        assertTrue(error.getMessage().contains("review"));
        assertTrue(error.getMessage().contains("allowed_roles"));
        assertTrue(error.getMessage().contains("value="));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(ru.hgd.sdlc.domain.auth.TeamRole.class)
    void resolvedSchemasAcceptEveryCanonicalTeamRole(ru.hgd.sdlc.domain.auth.TeamRole role) throws Exception {
        var validator = new JsonSchemaValidator(mapper);
        var node = mapper.readTree("{\"id\":\"review\",\"title\":\"Review\",\"type\":\"human_approval\",\"execution_context\":[],\"on_approve\":{\"transition\":\"done\"},\"on_rework\":{\"transition\":\"done\"}}");
        ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("assignee", role.name());
        var flow = mapper.readTree("{\"id\":\"f\",\"version\":\"1\",\"canonical_name\":\"f@1\",\"title\":\"Flow\",\"start_node_id\":\"review\",\"failure_node_id\":\"done\",\"nodes\":[]}");
        ((com.fasterxml.jackson.databind.node.ArrayNode) flow.get("nodes")).add(node);
        assertDoesNotThrow(() -> validator.validate(node, "schemas/node-human-approval-gate.schema.json"));
        assertDoesNotThrow(() -> validator.validate(flow, "schemas/flow.schema.json"));
        for (var global : ru.hgd.sdlc.domain.auth.GlobalRole.values()) {
            ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("assignee", global.name());
            assertThrows(ValidationException.class, () -> validator.validate(node, "schemas/node-human-approval-gate.schema.json"));
            assertThrows(ValidationException.class, () -> validator.validate(flow, "schemas/flow.schema.json"));
        }
    }

    @Test
    void schemasAlsoRejectLegacyAndInvalidAssignments() throws Exception {
        var validator = new JsonSchemaValidator(mapper);
        for (String schema : java.util.List.of("schemas/flow.schema.json", "schemas/node-human-approval-gate.schema.json")) {
            var node = mapper.readTree("{\"id\":\"review\",\"title\":\"Review\",\"type\":\"human_approval\",\"execution_context\":[],\"on_approve\":{\"transition\":\"done\"},\"on_rework\":{\"transition\":\"done\"},\"allowed_roles\":null}");
            var value = schema.contains("node-human") ? node : mapper.readTree("{\"id\":\"f\",\"version\":\"1\",\"canonical_name\":\"f@1\",\"title\":\"Flow\",\"start_node_id\":\"review\",\"failure_node_id\":\"done\",\"nodes\":[]}");
            if (!schema.contains("node-human")) ((com.fasterxml.jackson.databind.node.ArrayNode)value.get("nodes")).add(node);
            assertThrows(ValidationException.class, () -> validator.validate(value, schema));
        }
    }
}
