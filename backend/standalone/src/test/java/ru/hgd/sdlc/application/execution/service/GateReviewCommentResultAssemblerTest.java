package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReviewDisplayNames;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GateReviewCommentResultAssemblerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final GateReviewCommentResultAssembler assembler = new GateReviewCommentResultAssembler(
            new ReviewDisplayNames(users), new JsonPayloads(new ObjectMapper()));

    @Test void batchResolvesRootAndReplyAuthorsByIdWithoutFilteringDisabledUsers() {
        var first = UUID.randomUUID(); var second = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(
                User.builder().id(first).displayName("Иван Петров").enabled(true).build(),
                User.builder().id(second).displayName("Иван Петров").enabled(false).build()));
        var root = root(first);
        root.setReplies(List.of(GateReviewReplyEntity.builder().id(UUID.randomUUID()).authorUserId(second)
                .authorUsername("other-login").body("answer").build()));
        var result = assembler.comments(List.of(root, root(first)));
        assertEquals("Иван Петров", result.getFirst().authorDisplayName());
        assertEquals("Иван Петров", result.getFirst().replies().getFirst().authorDisplayName());
        assertEquals("saved-login", result.getFirst().authorUsername());
        assertEquals("other-login", result.getFirst().replies().getFirst().authorUsername());
        assertEquals("body", result.getFirst().body());
        assertEquals(second, result.getFirst().replies().getFirst().authorUserId());
        verify(users).findAllById(Set.of(first, second));
        assertEquals("saved-login", root.getAuthorUsername());
    }

    @Test void missingAndUnusableNamesFallBackToEachMessagesSavedUsername() {
        var missing = UUID.randomUUID();
        var nullName = UUID.randomUUID(); var emptyName = UUID.randomUUID(); var blankName = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(
                User.builder().id(nullName).build(), User.builder().id(emptyName).displayName("").build(),
                User.builder().id(blankName).displayName(" \t ").build()));
        for (var id : List.of(missing, nullName, emptyName, blankName)) {
            assertEquals("saved-login", assembler.comment(root(id)).authorDisplayName());
            assertEquals("reply-login", assembler.reply(GateReviewReplyEntity.builder().authorUserId(id)
                    .authorUsername("reply-login").build()).authorDisplayName());
        }
    }

    @Test void emptyDiscussionDoesNotFetchUsers() {
        assertTrue(assembler.comments(List.of()).isEmpty());
        verifyNoInteractions(users);
    }

    @Test void subsequentProjectionResolvesRenamedProfileWithoutCaching() {
        var id = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(User.builder().id(id).displayName("Before").build()),
                List.of(User.builder().id(id).displayName("After").build()));
        var message = root(id);
        assertEquals("Before", assembler.comment(message).authorDisplayName());
        assertEquals("After", assembler.comment(message).authorDisplayName());
    }

    @Test void historicalVisualContextRestoresQuoteAndChecksumFromLegacyArtifactColumns() {
        var root = root(UUID.randomUUID());
        root.setContextType("VISUAL");
        root.setArtifactPath(".hgsdlc/nodes/design/attempt-1/index.html");
        root.setArtifactContentSha256("a".repeat(64));
        root.setSelectedText("Original heading");
        root.setVisualContextJson("""
                {"artifact_version_id":"00000000-0000-0000-0000-000000000001","element_id":"title",
                 "point":{"x":0.3,"y":0.6},"viewport":{"width":1440,"height":900}}
                """);
        var result = assembler.comment(root);
        assertEquals("title", result.visualContext().elementId());
        assertEquals("Original heading", result.visualContext().quote());
        assertEquals("a".repeat(64), result.visualContext().fileSha256());
        assertEquals(root.getArtifactPath(), result.artifactContext().workspacePath());
    }

    private GateReviewCommentEntity root(UUID author) {
        return GateReviewCommentEntity.builder().id(UUID.randomUUID()).authorUserId(author)
                .authorUsername("saved-login").authorRole("QA").body("body").build();
    }
}
