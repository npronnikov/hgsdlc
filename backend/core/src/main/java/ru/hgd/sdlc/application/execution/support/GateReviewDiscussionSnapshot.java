package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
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

    public List<GateReviewCommentEntity> select(UUID gateId, List<GateReviewCommentEntity> comments,
            String expectedVersion, List<UUID> messageIds) {
        requireVersion(gateId, comments, expectedVersion);
        if (messageIds == null) {
            throw new ValidationException("selected_message_ids is required for a confirmed discussion");
        }
        var remaining = new LinkedHashSet<>(messageIds);
        if (remaining.contains(null) || remaining.size() != messageIds.size()) {
            throw new ValidationException("selected_message_ids must contain distinct message identifiers");
        }

        var selected = new ArrayList<GateReviewCommentEntity>();
        for (var root : comments) {
            if (!gateId.equals(root.getGateId())) continue;
            boolean includeRoot = remaining.remove(root.getId());
            var replies = root.getReplies().stream().filter(reply -> gateId.equals(reply.getGateId())
                    && root.getId().equals(reply.getRootCommentId()) && remaining.remove(reply.getId())).toList();
            if (includeRoot || !replies.isEmpty()) {
                selected.add(root.toBuilder().body(includeRoot ? root.getBody() : null).replies(replies).build());
            }
        }
        if (!remaining.isEmpty()) {
            throw new ConflictException("The selected message is absent from the Gate discussion");
        }
        return List.copyOf(selected);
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
