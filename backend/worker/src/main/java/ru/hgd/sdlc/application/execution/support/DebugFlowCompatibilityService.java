package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.FlowReferenceValidationService;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class DebugFlowCompatibilityService {
    private final WorkflowRepository flows;
    private final CatalogContentResolver content;
    private final FlowYamlParser parser;
    private final FlowReferenceValidationService references;
    private final AiInstructionEnvVarScanner envScanner;
    private final ObjectMapper json;

    public DebugFlowCompatibilityService(WorkflowRepository flows, CatalogContentResolver content,
            FlowYamlParser parser, FlowReferenceValidationService references,
            AiInstructionEnvVarScanner envScanner, ObjectMapper json) {
        this.flows = flows;
        this.content = content;
        this.parser = parser;
        this.references = references;
        this.envScanner = envScanner;
        this.json = json;
    }

    /** Same entry point for option GET and continuation POST; the caller supplies the draft version it observed. */
    public CompatibilityResult check(RunEntity run, long expectedResourceVersion) {
        if (run.getDebugFlowBaselineJson() == null) {
            throw new ValidationException("DEBUG_FLOW_BASELINE_MISSING");
        }
        FlowVersion draft = flows.findFirstByCanonicalName(run.getFlowCanonicalName()).orElse(null);
        if (draft == null) {
            if (run.getCatalogSnapshotJson() != null && expectedResourceVersion == 0) {
                return new CompatibilityResult(0, Map.of());
            }
            throw new NotFoundException("Flow not found: " + run.getFlowCanonicalName());
        }
        PublicationStatus publication = draft.getPublicationStatus();
        if (draft.getStatus() != FlowStatus.DRAFT
                || publication == PublicationStatus.PENDING_APPROVAL
                || publication == PublicationStatus.APPROVED
                || publication == PublicationStatus.PUBLISHING
                || publication == PublicationStatus.PUBLISHED) {
            throw new ValidationException("FLOW_DRAFT_NOT_EDITABLE");
        }
        if (draft.getResourceVersion() != expectedResourceVersion) {
            throw new ValidationException("FLOW_DRAFT_VERSION_CHANGED");
        }
        JsonNode baseline = readBaseline(run.getDebugFlowBaselineJson());
        JsonNode proposed = parser.parseNormalizedTree(content.resolveFlowYaml(draft));
        FlowModel originalModel = parser.modelFromNormalizedTree(baseline);
        FlowModel proposedModel = parser.modelFromNormalizedTree(proposed);
        FlowModel runtimeModel = readRuntimeModel(run.getFlowSnapshotJson());

        List<String> changed = new ArrayList<>();
        if (!Objects.equals(draft.getCodingAgent(), runtimeModel.getCodingAgent())) {
            changed.add("coding_agent");
        }
        JsonNode maskedOriginal = baseline.deepCopy();
        JsonNode maskedProposed = proposed.deepCopy();
        maskAiFields(maskedOriginal);
        maskAiFields(maskedProposed);
        maskDisplayFields(maskedOriginal);
        maskDisplayFields(maskedProposed);
        collectDifferences(maskedOriginal, maskedProposed, "", changed);
        List<NodeModel> originalNodes = originalModel.getNodes();
        List<NodeModel> proposedNodes = proposedModel.getNodes();
        for (int i = 0; i < Math.min(originalNodes.size(), proposedNodes.size()); i++) {
            NodeModel before = originalNodes.get(i);
            NodeModel after = proposedNodes.get(i);
            if ("ai".equals(before.getType()) && "ai".equals(after.getType())
                    && !envScanner.collectRequiredEnvVars(singleNodeFlow(before))
                    .equals(envScanner.collectRequiredEnvVars(singleNodeFlow(after)))) {
                changed.add("nodes[" + i + "].instruction.env");
            }
        }
        if (!changed.isEmpty()) {
            throw new ValidationException("FLOW_CHANGED_NEW_RUN_REQUIRED", List.copyOf(changed));
        }
        proposedModel.setCodingAgent(draft.getCodingAgent());
        var snapshot = content.readSnapshot(run.getCatalogSnapshotJson());
        if (snapshot == null) {
            references.validateAgentReferences(proposedModel, draft.getCodingAgent());
        } else {
            FlowModel newReferences = new FlowModel();
            newReferences.setNodes(proposedNodes.stream().map(node -> NodeModel.builder()
                    .skillRefs(node.getSkillRefs() == null ? List.of() : node.getSkillRefs().stream()
                            .filter(ref -> !snapshot.skills().containsKey(ref)).toList())
                    .subagentRefs(node.getSubagentRefs() == null ? List.of() : node.getSubagentRefs().stream()
                            .filter(ref -> !snapshot.subagents().containsKey(ref)).toList())
                    .build()).toList());
            references.validateAgentReferences(newReferences, draft.getCodingAgent());
        }
        Map<String, AiEdits> edits = new LinkedHashMap<>();
        for (NodeModel node : proposedNodes) {
            if ("ai".equals(node.getType())) {
                edits.put(node.getId(), new AiEdits(node.getInstruction(), node.getSkillRefs(), node.getSubagentRefs()));
            }
        }
        return new CompatibilityResult(expectedResourceVersion, Map.copyOf(edits));
    }

    private FlowModel singleNodeFlow(NodeModel node) {
        FlowModel flow = new FlowModel();
        flow.setNodes(List.of(node));
        return flow;
    }

    private JsonNode readBaseline(String baselineJson) {
        try {
            return json.readTree(baselineJson);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid debug flow baseline");
        }
    }

    private FlowModel readRuntimeModel(String snapshotJson) {
        try {
            return json.readValue(snapshotJson, FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow snapshot");
        }
    }

    private void maskDisplayFields(JsonNode tree) {
        if (tree instanceof ObjectNode root) root.remove(List.of("groups", "env_fields"));
        for (JsonNode node : tree.path("nodes")) {
            if (node instanceof ObjectNode object) object.remove("group_id");
        }
    }

    private void maskAiFields(JsonNode tree) {
        JsonNode nodes = tree.path("nodes");
        if (!nodes.isArray()) return;
        for (JsonNode node : nodes) {
            if (node.isObject() && "ai".equals(node.path("type").asText())) {
                ObjectNode object = (ObjectNode) node;
                object.remove("instruction");
                object.remove("skill_refs");
                object.remove("subagent_refs");
            }
        }
    }

    private void collectDifferences(JsonNode before, JsonNode after, String path, List<String> differences) {
        if (before.equals(after)) return;
        if (before.isObject() && after.isObject()) {
            var fields = new java.util.TreeSet<String>();
            before.fieldNames().forEachRemaining(fields::add);
            after.fieldNames().forEachRemaining(fields::add);
            for (String field : fields) {
                String childPath = path.isEmpty() ? field : path + "." + field;
                if (!before.has(field) || !after.has(field)) differences.add(childPath);
                else collectDifferences(before.get(field), after.get(field), childPath, differences);
            }
        } else if (before.isArray() && after.isArray()) {
            for (int i = 0; i < Math.max(before.size(), after.size()); i++) {
                String childPath = path + "[" + i + "]";
                if (i >= before.size() || i >= after.size()) differences.add(childPath);
                else collectDifferences(before.get(i), after.get(i), childPath, differences);
            }
        } else {
            differences.add(path);
        }
    }

    public record AiEdits(String instruction, List<String> skillRefs, List<String> subagentRefs) {}
    public record CompatibilityResult(long resourceVersion, Map<String, AiEdits> aiEdits) {}
}
