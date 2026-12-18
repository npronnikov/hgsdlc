package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.acp.AcpAttemptContext;
import ru.hgd.sdlc.application.execution.acp.AcpNodeContext;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

/** Maps owner-managed execution state to immutable ACP inputs. */
public final class AcpRuntimeSnapshots {
    private AcpRuntimeSnapshots() {
    }

    public static AcpRunLaunch run(RunEntity run) {
        return run == null ? null : new AcpRunLaunch(run.getId(), run.getWorkspaceRoot(), run.getLaunchSource(),
                TextUtil.trimToNull(run.getModelResolutionJson()) != null);
    }

    public static AcpNodeContext node(NodeModel node) {
        return node == null ? null : new AcpNodeContext(node.getId(), node.getInstruction());
    }

    public static AcpAttemptContext attempt(NodeExecutionEntity execution) {
        return execution == null ? null : new AcpAttemptContext(execution.getId(), execution.getNodeId(), execution.getAttemptNo());
    }
}
