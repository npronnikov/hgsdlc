package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import static org.junit.jupiter.api.Assertions.*;
import java.util.List;

class GateStepSummaryBuilderTest {
    @Test void approvalSummariesCarryContractAndEffectiveAssignmentWhileInputKeepsItsContract() {
        var builder = new GateStepSummaryBuilder();
        var approval = NodeModel.builder().id("review").nodeKind("human_approval").reviewers(List.of("qa")).build();
        var execution = NodeExecutionEntity.builder().attemptNo(1).build();
        for (var summary : List.of(builder.buildGateApproveStepSummary(approval, execution, "Approved"),
                builder.buildGateReworkStepSummary(approval, execution, true, "new_session", "Fix", "Comment"))) {
            assertEquals("role_review_v1", summary.get("human_approval_contract"));
            assertEquals("TEAM_MEMBER", summary.get("assignee_role"));
            assertEquals(List.of("QA"), summary.get("reviewers"));
        }
        var input = NodeModel.builder().id("input").nodeKind("human_input").allowedRoles(List.of("TEAM_MEMBER")).build();
        assertFalse(builder.buildGateSubmitStepSummary(input, execution, "Answer").containsKey("human_approval_contract"));
        assertFalse(builder.buildGateReworkStepSummary(input, execution, true, "new_session", "Fix", null)
                .containsKey("human_approval_contract"));
    }
}
