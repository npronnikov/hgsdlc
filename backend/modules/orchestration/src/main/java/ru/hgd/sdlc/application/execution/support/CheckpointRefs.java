package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

final class CheckpointRefs {
    private CheckpointRefs() {}

    static String forExecution(RunEntity run, NodeExecutionEntity execution, String alias) {
        return "refs/hgdlc/checkpoints/" + run.getId() + "/" + execution.getNodeId() + "/" + alias + "/"
                + (run.usesPerAttemptCheckpoints() ? "attempt-" + execution.getId() : "base");
    }

    static String forRevisit(RunEntity run, NodeExecutionEntity execution, String alias, boolean primary,
            String primaryCheckpointRef) {
        String expected = forExecution(run, execution, alias);
        if (primary && run.usesPerAttemptCheckpoints() && !expected.equals(primaryCheckpointRef)) {
            throw new ConflictException("Target checkpoint ref does not match execution: " + execution.getId());
        }
        if (primary && !run.usesPerAttemptCheckpoints() && TextUtil.trimToNull(primaryCheckpointRef) != null) {
            return primaryCheckpointRef;
        }
        return expected;
    }
}
