package ru.hgd.sdlc.application.catalog.workflow;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowValidationResult;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class FlowValidationService {
    private final FlowYamlParser flowYamlParser;
    private final FlowValidator flowValidator;

    public FlowValidationService(FlowYamlParser flowYamlParser, FlowValidator flowValidator) {
        this.flowYamlParser = flowYamlParser;
        this.flowValidator = flowValidator;
    }

    public FlowValidationResult validate(String flowYaml) {
        try {
            FlowModel model = flowYamlParser.parse(flowYaml);
            List<String> errors = flowValidator.validate(model);
            if (!errors.isEmpty()) return new FlowValidationResult(false, errors, Map.of());
            Map<String, FlowValidationResult.Assignments> assignments = new LinkedHashMap<>();
            for (NodeModel node : model.getNodes()) {
                if (NodeKind.HUMAN_APPROVAL.equals(flowValidator.normalizeNodeKind(node))) {
                    assignments.put(node.getId(), new FlowValidationResult.Assignments(
                            HumanApprovalContract.assignee(node).name(), HumanApprovalContract.reviewers(node), null));
                } else if (NodeKind.HUMAN_INPUT.equals(flowValidator.normalizeNodeKind(node))) {
                    assignments.put(node.getId(), new FlowValidationResult.Assignments(null, null,
                            node.getAllowedRoles() == null || node.getAllowedRoles().isEmpty()
                                    ? RoleAssignments.DEFAULT_INPUT_ROLES : node.getAllowedRoles()));
                } else if (node.getClarification() != null && node.getClarification().assignee() != null) {
                    assignments.put(node.getId(), new FlowValidationResult.Assignments(
                            node.getClarification().assignee(), null, null));
                }
            }
            return new FlowValidationResult(true, List.of(), assignments);
        } catch (ValidationException exception) {
            return new FlowValidationResult(false, exception.getErrors() == null
                    ? List.of(exception.getMessage()) : exception.getErrors(), Map.of());
        }
    }
}
