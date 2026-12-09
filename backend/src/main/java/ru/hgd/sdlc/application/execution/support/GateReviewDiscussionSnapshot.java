package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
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

    public void requireVersion(UUID gateId, List<GateReviewCommentEntity> comments, String expected) {
        if (expected == null || !expected.matches("[0-9a-f]{64}")) {
            throw new ValidationException("expected_discussion_version must identify a displayed discussion snapshot");
        }
        if (!expected.equals(version(gateId, comments))) {
            throw new ConflictException("The Gate discussion changed");
        }
    }
}
