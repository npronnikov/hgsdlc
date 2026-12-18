package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class GateStepSummaryBuilder {

    public Map<String, Object> buildGateSubmitStepSummary(NodeModel node, NodeExecutionEntity execution, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", TransitionName.ON_SUBMIT);
        data.put("decision", "submit");
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_submitted_input"));
        return data;
    }

    public Map<String, Object> buildGateApproveStepSummary(NodeModel node, NodeExecutionEntity execution, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", TransitionName.ON_APPROVE);
        data.put("decision", "approve");
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_approved"));
        appendApprovalContract(node, data);
        return data;
    }

    public Map<String, Object> buildGateReworkStepSummary(
            NodeModel node, NodeExecutionEntity execution,
            boolean keepChanges, String sessionPolicy,
            String reworkInstruction, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("step_id", node.getId());
        data.put("attempt", execution.getAttemptNo());
        data.put("status", "done");
        data.put("route", TransitionName.ON_REWORK);
        data.put("decision", "rework");
        data.put("keep_changes", keepChanges);
        data.put("session_policy", sessionPolicy);
        if (reworkInstruction != null) data.put("rework_instruction", reworkInstruction);
        if (comment != null) data.put("comment", comment);
        data.put("actions", List.of("user_requested_rework"));
        appendApprovalContract(node, data);
        return data;
    }
    private void appendApprovalContract(NodeModel node, Map<String, Object> data) {
        if ("human_approval".equals(node.getNodeKind()) || "human_approval".equals(node.getType())) {
            data.put(HumanApprovalContract.KEY, HumanApprovalContract.VERSION);
            data.put("assignee_role", HumanApprovalContract.assignee(node).name());
            data.put("reviewers", HumanApprovalContract.reviewers(node));
        }
    }
}
