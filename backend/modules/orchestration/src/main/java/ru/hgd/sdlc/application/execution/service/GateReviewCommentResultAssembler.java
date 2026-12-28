package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.StoredVisualReviewContext;
import ru.hgd.sdlc.application.execution.support.ReviewDisplayNames;
import ru.hgd.sdlc.application.execution.result.GateReviewCommentResult;
import ru.hgd.sdlc.application.execution.result.GateReviewReplyResult;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Enriches authorized results after receipt execution without mutating stored messages or receipts. */
@Component
public class GateReviewCommentResultAssembler {
    private final ReviewDisplayNames displayNames;
    private final JsonPayloads json;

    public GateReviewCommentResultAssembler(ReviewDisplayNames displayNames, JsonPayloads json) {
        this.displayNames = displayNames;
        this.json = json;
    }

    public List<GateReviewCommentResult> comments(List<GateReviewCommentEntity> roots) {
        var ids = new HashSet<UUID>();
        roots.forEach(root -> {
            ids.add(root.getAuthorUserId());
            root.getReplies().forEach(reply -> ids.add(reply.getAuthorUserId()));
        });
        var names = displayNames.resolve(ids);
        return roots.stream().map(root -> comment(root, names)).toList();
    }

    public GateReviewCommentResult comment(GateReviewCommentEntity root) {
        return comments(List.of(root)).getFirst();
    }

    public GateReviewReplyResult reply(GateReviewReplyEntity reply) {
        return reply(reply, displayNames.resolve(Set.of(reply.getAuthorUserId())));
    }

    private GateReviewCommentResult comment(GateReviewCommentEntity root, Map<UUID, String> names) {
        return new GateReviewCommentResult(root.getId(), root.getGateId(), root.getReviewCycleId(),
                root.getAuthorUserId(), root.getAuthorUsername(),
                names.getOrDefault(root.getAuthorUserId(), root.getAuthorUsername()), root.getAuthorRole(),
                root.getRepositoryAlias(), root.getFilePath(), root.getDiffSide(), root.getBaseSha(), root.getHeadSha(),
                root.getStartLine(), root.getStartColumn(), root.getEndLine(), root.getEndColumn(),
                root.getSelectedText(), root.getBody(), root.getCreatedAt(), root.getClientRequestId(),
                root.getReplies().stream().map(reply -> reply(reply, names)).toList(),
                root.getArtifactPath() == null ? null : new ru.hgd.sdlc.application.execution.result.RunArtifactContext(
                        root.getArtifactPath(), root.getArtifactContentSha256(), root.getProducerNodeId(),
                        root.getProducerNodeExecutionId(), root.getProducerAttemptNo()), StoredVisualReviewContext.read(root, json));
    }

    private GateReviewReplyResult reply(GateReviewReplyEntity reply, Map<UUID, String> names) {
        return new GateReviewReplyResult(reply.getId(), reply.getGateId(), reply.getRootCommentId(),
                reply.getAuthorUserId(), reply.getAuthorUsername(),
                names.getOrDefault(reply.getAuthorUserId(), reply.getAuthorUsername()), reply.getAuthorRole(),
                reply.getBody(), reply.getCreatedAt(), reply.getClientRequestId());
    }
}
