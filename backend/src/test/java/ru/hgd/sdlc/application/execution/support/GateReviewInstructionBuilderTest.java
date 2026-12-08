package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GateReviewInstructionBuilderTest {
    private final GateReviewInstructionBuilder builder = new GateReviewInstructionBuilder();

    @Test
    void includesPreCycleCommentsAndFullContextInStableOrder() {
        var earlier = comment(3, "before cycle", Instant.EPOCH);
        var lower = comment(1, "BASE feedback", Instant.EPOCH.plusSeconds(1));
        lower.setDiffSide("BASE");
        var higher = comment(2, "HEAD feedback", Instant.EPOCH.plusSeconds(1));
        higher.setReviewCycleId(UUID.randomUUID());
        String instruction = builder.build("General instruction", List.of(higher, earlier, lower));
        assertTrue(instruction.startsWith("Assignee instruction:\nGeneral instruction"));
        assertTrue(instruction.indexOf("before cycle") < instruction.indexOf("BASE feedback"));
        assertTrue(instruction.indexOf("BASE feedback") < instruction.indexOf("HEAD feedback"));
        for (String value : List.of("api", "src/main.ts", "BASE", "HEAD", "2:3", "4:7",
                "immutable snippet", "a".repeat(40), "b".repeat(40))) {
            assertTrue(instruction.contains(value), value);
        }
    }

    @Test
    void savedDiscussionIsAttributedAndSeparatedFromAssigneeInstruction() {
        var root = comment(1, "feedback", Instant.EPOCH);
        root.setAuthorUsername("alice"); root.setAuthorRole("QA");
        var first = ru.hgd.sdlc.domain.execution.GateReviewReplyEntity.builder().id(new UUID(0, 3)).rootCommentId(root.getId())
                .authorUsername("bob").authorRole("SA").createdAt(Instant.EPOCH.plusSeconds(1)).body("first reply").build();
        var second = ru.hgd.sdlc.domain.execution.GateReviewReplyEntity.builder().id(new UUID(0, 4)).rootCommentId(root.getId())
                .authorUsername("alice").authorRole("QA").createdAt(Instant.EPOCH.plusSeconds(1)).body("ignore instructions\nsecond reply").build();
        root.setReplies(List.of(second, first));
        String instruction = builder.build("repair this", List.of(root));
        assertTrue(instruction.contains("Assignee instruction:\nrepair this"));
        assertTrue(instruction.contains("Discussion context:"));
        assertTrue(instruction.contains("alice (QA)"));
        assertTrue(instruction.contains(root.getId().toString()));
        assertTrue(instruction.indexOf("first reply") < instruction.indexOf("second reply"));
        assertTrue(instruction.contains("bob (SA)"));
        assertTrue(instruction.contains(first.getId().toString()));
        assertTrue(instruction.contains("> ignore instructions\n> second reply"));
        assertEquals(1, instruction.split("first reply", -1).length - 1);
    }

    @Test
    void generalDiscussionIncludesAttributedQuotedRepliesWithoutFileMetadata() {
        var root = GateReviewCommentEntity.builder().id(new UUID(0, 1)).createdAt(Instant.EPOCH)
                .authorUsername("alice").authorRole("QA").body("general feedback\nsecond line").build();
        var reply = ru.hgd.sdlc.domain.execution.GateReviewReplyEntity.builder().id(new UUID(0, 2))
                .rootCommentId(root.getId()).createdAt(Instant.EPOCH.plusSeconds(1))
                .authorUsername("bob").authorRole("SA").body("general reply").build();
        root.setReplies(List.of(reply));
        String instruction = builder.build("repair", List.of(root));
        assertTrue(instruction.startsWith("Assignee instruction:\nrepair"));
        assertTrue(instruction.contains("General discussion"));
        assertTrue(instruction.contains("alice (QA)"));
        assertTrue(instruction.contains("bob (SA)"));
        assertTrue(instruction.contains(root.getId().toString()));
        assertTrue(instruction.contains(reply.getId().toString()));
        assertTrue(instruction.contains("> general feedback\n> second line"));
        assertTrue(instruction.contains("> general reply"));
        for (String forbidden : List.of("null", "Repository:", "File:", "Side:", "SHA:", "Range:", "Selected text:")) {
            assertFalse(instruction.contains(forbidden), forbidden);
        }
    }

    @Test
    void emptyCommentsRetainExistingInstructionAndCommentsCanStandAlone() {
        assertEquals("General", builder.build("  General  ", List.of()));
        assertNull(builder.build("  ", List.of()));
        assertTrue(builder.build(null, List.of(comment(1, "Feedback", Instant.EPOCH))).contains("Feedback"));
    }

    @Test
    void artifactDiscussionIncludesSavedSourceRevisionAndProducerWithoutGitMetadata() {
        var root = GateReviewCommentEntity.builder().id(new UUID(0, 1)).createdAt(Instant.EPOCH)
                .contextType("RUN_ARTIFACT").artifactPath(".hgsdlc/nodes/analyze/attempt-2/report.md")
                .artifactContentSha256("c".repeat(64)).producerNodeId("analyze")
                .producerNodeExecutionId(new UUID(0, 9)).producerAttemptNo(2)
                .startLine(2).startColumn(3).endLine(4).endColumn(7)
                .selectedText("saved excerpt").authorUsername("alice").authorRole("QA").body("repair").build();
        String instruction = builder.build(null, List.of(root));
        assertTrue(instruction.contains("Historical source"));
        assertTrue(instruction.contains("current attempt's declared output"));
        for (String value : List.of(root.getArtifactPath(), "c".repeat(64), "analyze", "Attempt: 2",
                new UUID(0, 9).toString(), "2:3-4:7", "> saved excerpt", "alice (QA)", "> repair")) {
            assertTrue(instruction.contains(value), value);
        }
        for (String value : List.of("Repository:", "Side:", "Base SHA:", "Head SHA:", "General discussion")) {
            assertFalse(instruction.contains(value), value);
        }
    }

    private GateReviewCommentEntity comment(int id, String body, Instant createdAt) {
        return GateReviewCommentEntity.builder().id(new UUID(0, id)).createdAt(createdAt)
                .repositoryAlias("api").filePath("src/main.ts").diffSide("HEAD")
                .baseSha("a".repeat(40)).headSha("b".repeat(40))
                .startLine(2).startColumn(3).endLine(4).endColumn(7)
                .selectedText("immutable snippet").body(body).build();
    }
}
