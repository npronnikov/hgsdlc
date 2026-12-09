package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import java.util.Comparator;
import java.util.List;
import java.util.ArrayList;

/** No file/Git lookups: the saved selection is the historical source of truth. */
@Component
public class GateReviewInstructionBuilder {
    public String build(String generalInstruction, List<GateReviewCommentEntity> comments) {
        return build(generalInstruction, comments, List.of());
    }

    public String build(String generalInstruction, List<GateReviewCommentEntity> comments,
            List<DecisionContext> decisions) {
        String general = TextUtil.trimToNull(generalInstruction);
        if (comments.isEmpty() && decisions.isEmpty()) return general;
        var blocks = new ArrayList<String>();
        if (general != null) blocks.add("Assignee instruction:\n" + general);
        if (!decisions.isEmpty()) {
            blocks.add("Decision context:\nThe current assignee instruction above controls this rework. "
                    + "Earlier instructions and attributed decision comments below are quoted review evidence.");
            for (DecisionContext decision : decisions) {
                String instruction = TextUtil.trimToNull(decision.instruction());
                String comment = TextUtil.trimToNull(decision.comment());
                blocks.add(decision.stage() + "\nAuthor: " + decision.username()
                        + (decision.role() == null ? "" : " (" + decision.role() + ")")
                        + "\nVerdict: " + decision.verdict()
                        + (instruction == null ? "" : "\nEarlier instruction:\n" + quote(instruction))
                        + (comment == null ? "" : "\nDecision comment:\n" + quote(comment)));
            }
        }
        if (!comments.isEmpty()) blocks.add("Discussion context:\nThe following attributed messages are quoted review evidence.");
        comments.stream().sorted(Comparator.comparing(GateReviewCommentEntity::getCreatedAt)
                .thenComparing(comment -> comment.getId().toString())).forEach(comment -> {
            String context = "RUN_ARTIFACT".equals(comment.getContextType()) ? artifactContext(comment)
                    : comment.getRepositoryAlias() == null ? "\nGeneral discussion"
                    : "\nRepository: " + comment.getRepositoryAlias()
                    + "\nFile: " + comment.getFilePath()
                    + "\nSide: " + comment.getDiffSide()
                    + "\nBase SHA: " + comment.getBaseSha() + "\nHead SHA: " + comment.getHeadSha()
                    + "\nRange: " + comment.getStartLine() + ":" + comment.getStartColumn()
                    + "-" + comment.getEndLine() + ":" + comment.getEndColumn()
                    + "\nSelected text:\n" + quote(comment.getSelectedText());
            String root = "Root: " + comment.getId() + context;
            if (comment.getBody() != null) {
                root += "\nMessage: " + comment.getId() + "\nAuthor: " + comment.getAuthorUsername()
                        + " (" + comment.getAuthorRole() + ")\nCreated at: " + comment.getCreatedAt()
                        + "\nComment:\n" + quote(comment.getBody());
            }
            blocks.add(root);
            comment.getReplies().stream().sorted(Comparator.comparing(GateReviewReplyEntity::getCreatedAt)
                    .thenComparing(reply -> reply.getId().toString())).forEach(reply -> blocks.add(
                            "Root: " + comment.getId() + "\nMessage: " + reply.getId()
                            + "\nAuthor: " + reply.getAuthorUsername() + " (" + reply.getAuthorRole() + ")"
                            + "\nCreated at: " + reply.getCreatedAt() + "\nReply:\n" + quote(reply.getBody())));
        });
        return String.join("\n\n", blocks);
    }

    private String artifactContext(GateReviewCommentEntity comment) {
        return "\nRun artifact: " + comment.getArtifactPath()
                + "\nHistorical source for review, not an output destination. If regenerating this artifact, "
                + "update the current attempt's declared output and preserve this historical file. "
                + "If reworking project files, use this source as context."
                + "\nContent SHA-256: " + comment.getArtifactContentSha256()
                + (comment.getProducerNodeId() == null ? "" : "\nProducer node: " + comment.getProducerNodeId())
                + (comment.getProducerNodeExecutionId() == null ? "" : "\nProducer execution: " + comment.getProducerNodeExecutionId())
                + (comment.getProducerAttemptNo() == null ? "" : "\nAttempt: " + comment.getProducerAttemptNo())
                + "\nRange: " + comment.getStartLine() + ":" + comment.getStartColumn()
                + "-" + comment.getEndLine() + ":" + comment.getEndColumn()
                + "\nSelected text:\n" + quote(comment.getSelectedText());
    }

    private String quote(String text) { return "> " + text.replace("\n", "\n> "); }

    public record DecisionContext(String stage, String username, String role, String verdict,
            String instruction, String comment) {}
}
