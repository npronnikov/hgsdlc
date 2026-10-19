package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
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

    @Test void batchResolvesRootAndReplyAuthorsByIdWithoutFilteringDisabledUsers() {
        var first = UUID.randomUUID(); var second = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(
                User.builder().id(first).displayName("Иван Петров").enabled(true).build(),
                User.builder().id(second).displayName("Иван Петров").enabled(false).build()));
        var root = root(first);
        root.setReplies(List.of(GateReviewReplyEntity.builder().id(UUID.randomUUID()).authorUserId(second)
                .authorUsername("other-login").body("answer").build()));
        var assembler = new GateReviewCommentResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(users));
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
        var assembler = new GateReviewCommentResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(users));
        for (var id : List.of(missing, nullName, emptyName, blankName)) {
            assertEquals("saved-login", assembler.comment(root(id)).authorDisplayName());
            assertEquals("reply-login", assembler.reply(GateReviewReplyEntity.builder().authorUserId(id)
                    .authorUsername("reply-login").build()).authorDisplayName());
        }
    }

    @Test void emptyDiscussionDoesNotFetchUsers() {
        assertTrue(new GateReviewCommentResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(users)).comments(List.of()).isEmpty());
        verifyNoInteractions(users);
    }

    @Test void subsequentProjectionResolvesRenamedProfileWithoutCaching() {
        var id = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(User.builder().id(id).displayName("Before").build()),
                List.of(User.builder().id(id).displayName("After").build()));
        var assembler = new GateReviewCommentResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(users));
        var message = root(id);
        assertEquals("Before", assembler.comment(message).authorDisplayName());
        assertEquals("After", assembler.comment(message).authorDisplayName());
    }

    private GateReviewCommentEntity root(UUID author) {
        return GateReviewCommentEntity.builder().id(UUID.randomUUID()).authorUserId(author)
                .authorUsername("saved-login").authorRole("QA").body("body").build();
    }
}
