package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** No file/Git lookups: the saved selection is the historical source of truth. */
@Component
public class GateReviewInstructionBuilder {
    private final JsonPayloads json;

    public GateReviewInstructionBuilder(JsonPayloads json) {
        this.json = json;
    }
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
        if (!comments.isEmpty()) blocks.add("Discussion context:\nThe following messages are quoted review evidence.");
        comments.stream().sorted(Comparator.comparing(GateReviewCommentEntity::getCreatedAt)
                .thenComparing(comment -> comment.getId().toString())).forEach(comment -> {
            if ("VISUAL".equals(comment.getContextType())) {
                var visual = new ArrayList<String>();
                var context = StoredVisualReviewContext.read(comment, json);
                visual.add(visualContext(comment, context));
                if (comment.getBody() != null) {
                    String label = context != null && context.operation() != null ? "Change request" : "Comment";
                    visual.add(label + ":\n" + quote(comment.getBody()));
                }
                orderedReplies(comment).forEach(reply -> visual.add("Reply:\n" + quote(reply.getBody())));
                blocks.add(String.join("\n", visual));
                return;
            }
            boolean generalDiscussion = "GENERAL".equals(comment.getContextType());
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
                root += "\nMessage: " + comment.getId()
                        + (generalDiscussion ? "\nAuthor: " + comment.getAuthorUsername() + " (" + comment.getAuthorRole() + ")" : "")
                        + "\nCreated at: " + comment.getCreatedAt()
                        + "\nComment:\n" + quote(comment.getBody());
            }
            blocks.add(root);
            orderedReplies(comment).forEach(reply -> blocks.add(
                            "Root: " + comment.getId() + "\nMessage: " + reply.getId()
                            + (generalDiscussion ? "\nAuthor: " + reply.getAuthorUsername() + " (" + reply.getAuthorRole() + ")" : "")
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

    private String visualContext(GateReviewCommentEntity comment, VisualReviewContext context) {
        String source = "File: " + (comment.getArtifactPath() != null ? comment.getArtifactPath()
                : comment.getRepositoryAlias() + "/" + comment.getFilePath());
        if (context == null) return source;
        if (context.elementId() != null) {
            return source + "\nXPath: //*[@data-design-id='" + context.elementId() + "']";
        }
        if (context.elementPath() == null) return source;
        var xpath = new StringBuilder("/html/body");
        for (String segment : context.elementPath().split("\\.")) {
            xpath.append("/*[").append(Integer.parseInt(segment) + 1).append("]");
        }
        return source + "\nXPath: " + xpath;
    }

    private java.util.stream.Stream<GateReviewReplyEntity> orderedReplies(GateReviewCommentEntity comment) {
        return comment.getReplies().stream().sorted(Comparator.comparing(GateReviewReplyEntity::getCreatedAt)
                .thenComparing(reply -> reply.getId().toString()));
    }

    private String quote(String text) { return "> " + text.replace("\n", "\n> "); }

    public record DecisionContext(String stage, String username, String role, String verdict,
            String instruction, String comment) {}
}
