package ru.hgd.sdlc.application.catalog.workflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.content.YamlErrorDetails;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
public class FlowYamlParser {
    private final ObjectMapper yamlMapper;
    private final JsonSchemaValidator schemaValidator;

    public FlowYamlParser(JsonSchemaValidator schemaValidator) {
        this.yamlMapper = new ObjectMapper(new YAMLFactory())
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        this.schemaValidator = schemaValidator;
    }

    public FlowModel parse(String flowYaml) {
        return toModel(parseNormalizedTree(flowYaml));
    }

    /** The validated source tree, before FlowModel defaults and runtime transformations. */
    public JsonNode parseNormalizedTree(String flowYaml) {
        if (flowYaml == null || flowYaml.isBlank()) {
            throw new ValidationException("flow_yaml is required");
        }
        JsonNode root = readTree(flowYaml);
        if (root == null || !root.isObject()) {
            throw new ValidationException("flow_yaml must contain a flow object");
        }
        normalizeVersion(root);
        normalizeNodeTypes(root);
        validateAndNormalizeAssignments(root);
        schemaValidator.validate(root, "schemas/flow.schema.json");
        validateNodes(root);
        // Preserve the same model binding validation as parse().
        toModel(root);
        return root;
    }

    public FlowModel modelFromNormalizedTree(JsonNode tree) {
        return toModel(tree);
    }

    private JsonNode readTree(String yaml) {
        try {
            return yamlMapper.readTree(yaml);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid flow_yaml: " + YamlErrorDetails.describe(ex, 0));
        }
    }

    private void normalizeVersion(JsonNode root) {
        if (root == null || !root.isObject()) {
            return;
        }
        JsonNode version = root.get("version");
        if (version != null && version.isNumber()) {
            ((ObjectNode) root).put("version", version.asText());
        }
    }

    private FlowModel toModel(JsonNode root) {
        try {
            return yamlMapper.treeToValue(root, FlowModel.class);
        } catch (Exception ex) {
            throw new ValidationException("Unable to parse flow_yaml: " + ex.getMessage());
        }
    }

    private void validateNodes(JsonNode root) {
        JsonNode nodes = root.get("nodes");
        if (nodes == null || !nodes.isArray()) {
            return;
        }
        for (JsonNode node : nodes) {
            String type = text(node.get("type"));
            String schemaPath = resolveSchema(type);
            if (schemaPath == null) {
                throw new ValidationException("Node " + node.path("id").asText("?") + ": Unsupported node type or kind");
            }
            try {
                schemaValidator.validate(node, schemaPath);
            } catch (ValidationException error) {
                throw new ValidationException("Node " + node.path("id").asText("?") + ": " + error.getMessage());
            }
        }
    }

    private void normalizeNodeTypes(JsonNode root) {
        if (root == null || !root.isObject()) {
            return;
        }
        JsonNode nodes = root.get("nodes");
        if (nodes == null || !nodes.isArray()) {
            return;
        }
        for (JsonNode node : nodes) {
            if (!node.isObject()) {
                continue;
            }
            String type = text(node.get("type"));
            String nodeKind = text(node.get("node_kind"));
            String normalizedType = normalize(type);
            if ((nodeKind == null || nodeKind.isBlank()) && "executor".equals(normalizedType)) {
                nodeKind = text(node.get("executor_kind"));
            }
            if ((nodeKind == null || nodeKind.isBlank()) && "gate".equals(normalizedType)) {
                nodeKind = text(node.get("gate_kind"));
            }
            if (nodeKind == null || nodeKind.isBlank()) {
                continue;
            }
            if ("executor".equals(normalizedType) || "gate".equals(normalizedType)) {
                ((ObjectNode) node).put("type", nodeKind);
            }
        }
    }

    private void validateAndNormalizeAssignments(JsonNode root) {
        if (root == null || !root.path("nodes").isArray()) {
            return;
        }
        for (JsonNode node : root.path("nodes")) {
            String kind = text(node.get("node_kind"));
            if (kind == null || kind.isBlank()) {
                kind = text(node.get("type"));
            }
            String id = node.path("id").asText();
            if (node.has("clarification")) {
                normalizeClarification(node, kind, id);
            }
            if (NodeKind.HUMAN_INPUT.equals(normalize(kind)) && node.has("allowed_roles")) {
                JsonNode raw = node.get("allowed_roles");
                if (!raw.isArray()) throw assignmentError(id, "allowed_roles", raw);
                var values = new java.util.ArrayList<String>();
                for (JsonNode role : raw) {
                    if (!role.isTextual()) throw assignmentError(id, "allowed_roles", raw);
                    values.add(role.asText());
                }
                var normalized = yamlMapper.createArrayNode();
                FlowRoleValidation.normalizeInputRoles(id, values).forEach(normalized::add);
                ((ObjectNode) node).set("allowed_roles", normalized);
            }
            if (!NodeKind.HUMAN_APPROVAL.equals(normalize(kind))) continue;
            if (node.has("allowedRoles")) {
                throw assignmentError(id, "allowedRoles", node.get("allowedRoles"));
            }
            if (node.has("allowed_roles")) {
                throw assignmentError(id, "allowed_roles", node.get("allowed_roles"));
            }
            if (node.has("assignee")) {
                JsonNode role = node.get("assignee");
                if (!role.isTextual()) {
                    throw assignmentError(id, "assignee", role);
                }
                ((ObjectNode) node).put("assignee", FlowRoleValidation.normalizeTeamRole(id, "assignee", role.asText()));
            }
            if (node.has("reviewers")) {
                JsonNode reviewers = node.get("reviewers");
                if (!reviewers.isArray() || reviewers.isEmpty()) {
                    throw assignmentError(id, "reviewers", reviewers);
                }
                var values = new java.util.ArrayList<String>();
                for (JsonNode role : reviewers) {
                    if (!role.isTextual()) throw assignmentError(id, "reviewers", reviewers);
                    values.add(role.asText());
                }
                String assignee = node.has("assignee") ? node.get("assignee").asText() : null;
                var normalized = yamlMapper.createArrayNode();
                FlowRoleValidation.normalizeApprovalReviewers(id, assignee, values).forEach(normalized::add);
                ((ObjectNode) node).set("reviewers", normalized);
            }
        }
    }

    private void normalizeClarification(JsonNode node, String kind, String id) {
        if (!NodeKind.AI.equals(normalize(kind)) || !NodeKind.AI.equals(normalize(text(node.get("type"))))) {
            throw new ValidationException("Node " + id + ": clarification is only allowed for AI nodes");
        }
        JsonNode clarification = node.get("clarification");
        if (!(clarification instanceof ObjectNode config)) {
            throw assignmentError(id, "clarification", clarification);
        }
        if (config.has("assignee")) {
            JsonNode role = config.get("assignee");
            if (!role.isTextual()) {
                throw assignmentError(id, "clarification.assignee", role);
            }
            config.put("assignee", FlowRoleValidation.normalizeTeamRole(id, "clarification.assignee", role.textValue()));
        }
    }

    private ValidationException assignmentError(String id, String field, JsonNode value) {
        return new ValidationException("Node " + id + ": invalid " + field + " value=" + value);
    }

    private String resolveSchema(String type) {
        if (type == null) {
            return null;
        }
        String normalizedType = normalize(type);
        if (NodeKind.AI.equals(normalizedType)) {
            return "schemas/node-ai.schema.json";
        }
        if (NodeKind.COMMAND.equals(normalizedType)) {
            return "schemas/node-command.schema.json";
        }
        if (NodeKind.HUMAN_INPUT.equals(normalizedType)) {
            return "schemas/node-human-input-gate.schema.json";
        }
        if (NodeKind.HUMAN_APPROVAL.equals(normalizedType)) {
            return "schemas/node-human-approval-gate.schema.json";
        }
        if (NodeKind.TERMINAL.equals(normalizedType)) {
            return "schemas/node-terminal.schema.json";
        }
        if (NodeKind.EXTERNAL_GATE.equals(normalizedType)) {
            return "schemas/node-external-gate.schema.json";
        }
        return null;
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        return value.trim().toLowerCase().replace(' ', '_').replace('-', '_');
    }

    private String text(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return node.asText();
    }
}
