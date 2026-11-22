package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class AiClarificationPolicy {
    private AiClarificationPolicy() {}

    public static boolean isAvailable(RunEntity run, NodeModel node) {
        String kind = node.getNodeKind() == null ? node.getType() : node.getNodeKind();
        if (!NodeKind.AI.equals(TextUtil.normalize(kind)) || node.getClarification() == null
                || !Boolean.TRUE.equals(node.getClarification().enabled())) {
            return false;
        }
        RunGateMode mode = run.getGateMode() == null ? RunGateMode.REQUIRE_ALL_GATES : run.getGateMode();
        return switch (mode) {
            case REQUIRE_ALL_GATES -> true;
            case REQUIRE_PO_GATES_ONLY -> assignee(node) == TeamRole.PRODUCT_OWNER;
            case SKIP_ALL_GATES -> false;
        };
    }

    public static TeamRole assignee(NodeModel node) {
        String configuredRole = node.getClarification() == null ? null : node.getClarification().assignee();
        return configuredRole == null ? null : TeamRole.valueOf(configuredRole);
    }
}
