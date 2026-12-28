package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GateReviewInstructionBuilderTest {
    private final GateReviewInstructionBuilder builder = new GateReviewInstructionBuilder(new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()));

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
    void fileDiscussionOmitsAuthorsAndIsSeparatedFromAssigneeInstruction() {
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
        assertFalse(instruction.contains("alice (QA)"));
        assertTrue(instruction.contains(root.getId().toString()));
        assertTrue(instruction.indexOf("first reply") < instruction.indexOf("second reply"));
        assertFalse(instruction.contains("bob (SA)"));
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
                new UUID(0, 9).toString(), "2:3-4:7", "> saved excerpt", "> repair")) {
            assertTrue(instruction.contains(value), value);
        }
        for (String value : List.of("Repository:", "Side:", "Base SHA:", "Head SHA:", "General discussion")) {
            assertFalse(instruction.contains(value), value);
        }
        assertFalse(instruction.contains("alice (QA)"));
    }

    @Test
    void selectedVisualReplyRetainsAnchorWithoutUnselectedRootText() {
        var root = comment(1, "unselected root", Instant.EPOCH);
        root.setGateId(UUID.randomUUID());
        root.setContextType("VISUAL");
        root.setFilePath("design/index.html");
        root.setSelectedText(null);
        root.setVisualContextJson("""
                {"file_sha256":"abcd","element_path":"0.1","point":{"x":0.3,"y":0.6},"viewport":{"width":1440,"height":900},"quote":"Heading"}
                """);
        var reply = ru.hgd.sdlc.domain.execution.GateReviewReplyEntity.builder().id(new UUID(0, 2))
                .gateId(root.getGateId()).rootCommentId(root.getId()).createdAt(Instant.EPOCH.plusSeconds(1))
                .authorUsername("bob").authorRole("SA").body("selected reply").build();
        root.setReplies(List.of(reply));
        var json = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules());
        var snapshots = new GateReviewDiscussionSnapshot(json);
        var selected = snapshots.select(root.getGateId(), List.of(root), snapshots.version(root.getGateId(), List.of(root)), List.of(reply.getId()));
        String instruction = builder.build(null, selected);
        for (String fragment : List.of("File: api/design/index.html", "XPath: /html/body/*[1]/*[2]", "selected reply")) {
            assertTrue(instruction.contains(fragment), fragment);
        }
        assertFalse(instruction.contains("unselected root"));
        assertFalse(instruction.contains("Heading"));
        assertFalse(instruction.contains("abcd"));
        assertFalse(instruction.contains("bob (SA)"));
    }

    @Test
    void visualImageAndIdentifiedHtmlContainOnlyFileAnchorAndComment() {
        var root = comment(1, "repair", Instant.EPOCH);
        root.setContextType("VISUAL");
        root.setFilePath("design/index.html");
        root.setVisualContextJson("{\"element_id\":\"heading\",\"quote\":\"original\",\"file_sha256\":\"hash\"}");
        root.setAuthorUsername("alice");
        assertTrue(builder.build(null, List.of(root)).endsWith(
                "File: api/design/index.html\nXPath: //*[@data-design-id='heading']\nComment:\n> repair"));
        root.setFilePath("design/logo.svg");
        root.setVisualContextJson("{\"quote\":\"\",\"file_sha256\":\"hash\"}");
        assertTrue(builder.build(null, List.of(root)).endsWith("File: api/design/logo.svg\nComment:\n> repair"));
    }

    @Test
    void includesVisualChangeRequestWithSourceAndAnchor() {
        var root = comment(1, "Изменить цвет текста (color) на var(--accent)", Instant.EPOCH);
        root.setContextType("VISUAL");
        root.setFilePath("design/index.html");
        root.setVisualContextJson("""
                {"element_id":"heading","operation":{"type":"set_style_token","property":"color","old":null,"new":"--accent"}}
                """);
        assertTrue(builder.build(null, List.of(root)).endsWith(
                "File: api/design/index.html\nXPath: //*[@data-design-id='heading']\nChange request:\n> " + root.getBody()));
        root.setArtifactPath(".hgsdlc/nodes/produce/attempt-1/index.html");
        assertFalse(builder.build(null, List.of(root)).contains("Preserve the reviewed attempt"));
    }

    private GateReviewCommentEntity comment(int id, String body, Instant createdAt) {
        return GateReviewCommentEntity.builder().id(new UUID(0, id)).createdAt(createdAt)
                .repositoryAlias("api").filePath("src/main.ts").diffSide("HEAD")
                .baseSha("a".repeat(40)).headSha("b".repeat(40))
                .startLine(2).startColumn(3).endLine(4).endColumn(7)
                .selectedText("immutable snippet").body(body).build();
    }
}
