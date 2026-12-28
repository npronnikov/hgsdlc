package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;

public final class StoredVisualReviewContext {
    private StoredVisualReviewContext() {}

    public static VisualReviewContext read(GateReviewCommentEntity root, JsonPayloads json) {
        if (root.getVisualContextJson() == null) return null;
        var context = json.parse(root.getVisualContextJson(), VisualReviewContext.class);
        return context.withSource(context.fileSha256() == null ? root.getArtifactContentSha256() : context.fileSha256(),
                context.quote() == null ? root.getSelectedText() : context.quote());
    }
}
