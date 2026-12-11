package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.StoredCatalogContent;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class ExternalGateScheduleBindingService {
    private final WorkflowRepository workflows;
    private final Optional<LegacyRunPreparation> contents;
    private final FlowYamlParser parser;
    private final ExternalGateBindingService bindingService;

    public ExternalGateScheduleBindingService(WorkflowRepository workflows, Optional<LegacyRunPreparation> contents,
            FlowYamlParser parser, ExternalGateBindingService bindingService) {
        this.workflows = workflows;
        this.contents = contents;
        this.parser = parser;
        this.bindingService = bindingService;
    }

    public static class BindingException extends ValidationException {
        private final String errorCode;

        public BindingException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }

        public String getErrorCode() { return errorCode; }
    }

    public Map<String, String> resolve(UUID projectId, String flowName, Map<String, String> requested) {
        FlowModel flow = flow(flowName);
        Map<String, String> choices = requested == null ? Map.of() : requested;
        Map<String, String> result = new LinkedHashMap<>();
        for (NodeModel node : flow.getNodes()) {
            if (!isGate(node)) continue;
            try {
                result.put(node.getId(), bindingService.resolveAdapter(node, projectId, choices).adapter().getId());
            } catch (ValidationException ex) {
                throw classify(ex);
            }
        }
        if (!result.keySet().containsAll(choices.keySet())) {
            throw new BindingException("EXTERNAL_GATE_FLOW_CHANGED", "Unknown external gate node in selection");
        }
        return Map.copyOf(result);
    }

    public Map<String, String> validateStored(UUID projectId, String flowName, Map<String, String> stored) {
        FlowModel flow = flow(flowName);
        Set<String> nodes = flow.getNodes().stream().filter(ExternalGateScheduleBindingService::isGate)
                .map(NodeModel::getId).collect(Collectors.toSet());
        Map<String, String> choices = stored == null ? Map.of() : stored;
        if (!nodes.equals(choices.keySet())) {
            throw new BindingException("EXTERNAL_GATE_FLOW_CHANGED",
                    "External gate nodes changed; update the schedule bindings");
        }
        for (NodeModel node : flow.getNodes()) {
            if (!isGate(node)) continue;
            try {
                bindingService.resolveAdapter(node, projectId, choices);
            } catch (ValidationException ex) {
                throw classify(ex);
            }
        }
        return choices;
    }

    private FlowModel flow(String name) {
        var version = workflows.findFirstByCanonicalName(name)
                .orElseThrow(() -> new BindingException("EXTERNAL_GATE_FLOW_CHANGED", "Flow not found: " + name));
        if (version.getStatus() != FlowStatus.PUBLISHED) {
            throw new BindingException("EXTERNAL_GATE_FLOW_CHANGED", "Flow is not published: " + name);
        }
        return parser.parse(contents.map(source -> source.resolveFlowYaml(version)).orElseGet(() -> StoredCatalogContent.resolveFlowYaml(version)));
    }

    private static boolean isGate(NodeModel node) {
        return node != null && NodeKind.EXTERNAL_GATE.equals(
                node.getNodeKind() == null ? node.getType() : node.getNodeKind());
    }

    private static BindingException classify(ValidationException ex) {
        String message = ex.getMessage();
        String code = message != null && message.startsWith("EXTERNAL_ADAPTER_MISSING")
                ? "EXTERNAL_ADAPTER_MISSING" : "EXTERNAL_ADAPTER_CHOICE_INVALID";
        return new BindingException(code, message);
    }
}
