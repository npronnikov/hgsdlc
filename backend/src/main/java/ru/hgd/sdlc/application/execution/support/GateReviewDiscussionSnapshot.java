package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class GateReviewDiscussionSnapshot {
    private final JsonPayloads json;

    /** Uses persisted messages and attribution, before projecting current profile names for display. */
    public String version(UUID gateId, List<GateReviewCommentEntity> comments) {
        return ChecksumUtil.sha256(gateId + ":" + json.toJson(comments));
    }
}
