package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GateReviewStateResultAssemblerTest {
    final UserRepository users = mock(UserRepository.class);
    final GateReviewStateResultAssembler assembler = new GateReviewStateResultAssembler(new ru.hgd.sdlc.application.execution.support.ReviewDisplayNames(users));

    @Test void batchResolvesDistinctParticipantsIncludingDisabledUsersAndLeavesUnclaimedSlotsUnnamed() {
        var author = UUID.randomUUID(); var other = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(User.builder().id(author).displayName("Иван").build(),
                User.builder().id(other).displayName("Иван").enabled(false).build()));
        var state = state(author, List.of(slot(author), slot(other), slot(null)));
        var view = assembler.project(state);
        assertSame(state, view.state());
        assertEquals("Иван", view.initiatedByDisplayName());
        assertEquals("Иван", view.reviewerDisplayNames().get(state.slots().get(0).id()));
        assertEquals("Иван", view.reviewerDisplayNames().get(state.slots().get(1).id()));
        assertFalse(view.reviewerDisplayNames().containsKey(state.slots().get(2).id()));
        verify(users).findAllById(Set.of(author, other));
        verifyNoMoreInteractions(users);
    }

    @Test void missingNullEmptyAndBlankProfilesUseEachSavedUsername() {
        var missing = UUID.randomUUID(); var nullName = UUID.randomUUID();
        var empty = UUID.randomUUID(); var blank = UUID.randomUUID();
        when(users.findAllById(any())).thenReturn(List.of(User.builder().id(nullName).build(),
                User.builder().id(empty).displayName("").build(), User.builder().id(blank).displayName(" \t ").build()));
        for (var author : List.of(missing, nullName, empty, blank)) {
            var state = state(author, List.of(slot(author)));
            var view = assembler.project(state);
            assertEquals("initial-login", view.initiatedByDisplayName());
            assertEquals("reviewer-login", view.reviewerDisplayNames().get(state.slots().getFirst().id()));
        }
    }

    @Test void initialUnclaimedStateSkipsUserLookup() {
        var state = new GateReviewStateResult(UUID.randomUUID(), UUID.randomUUID(), GateStatus.AWAITING_ASSIGNEE_DECISION,
                0, TeamRole.PRODUCT_OWNER, null, List.of(slot(null)));
        var view = assembler.project(state);
        assertNull(view.initiatedByDisplayName());
        assertTrue(view.reviewerDisplayNames().isEmpty());
        verifyNoInteractions(users);
    }

    GateReviewStateResult state(UUID author, List<GateReviewStateResult.Slot> slots) {
        return new GateReviewStateResult(UUID.randomUUID(), UUID.randomUUID(), GateStatus.REVIEW_IN_PROGRESS, 2,
                TeamRole.PRODUCT_OWNER, new GateReviewStateResult.Cycle(UUID.randomUUID(), GateReviewVerdict.APPROVE,
                "{}", author, "initial-login", GateReviewCycleStatus.IN_PROGRESS, null, null, 1), slots);
    }

    GateReviewStateResult.Slot slot(UUID author) {
        return new GateReviewStateResult.Slot(UUID.randomUUID(), TeamRole.QA, author, author == null ? null : "reviewer-login",
                GateReviewSlotStatus.PENDING, null, null, null, 0);
    }
}
