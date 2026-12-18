package ru.hgd.sdlc.application.useractivity.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.model.UserActivityPage;
import ru.hgd.sdlc.application.useractivity.model.UserActivityQuery;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySummary;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserActivityQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    private final UserActivityRepository repository = mock(UserActivityRepository.class);
    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final UserActivityQueryService service = new UserActivityQueryService(repository, settings, writer, clock);

    private final User admin = user("admin", GlobalRole.ADMIN, null);
    private final User member = user("bob", null, TeamRole.DEV);

    @BeforeEach
    void setUp() {
        when(clock.now()).thenReturn(NOW);
    }

    @Test
    void adminListKeepsRequestedFilters() {
        service.list(UserActivityQuery.builder().userId("alice").eventTypes(Set.of("LOGIN", "login_failed")).build(), admin);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.userId()).isEqualTo("alice");
        assertThat(filter.eventTypes()).containsExactlyInAnyOrder("LOGIN", "LOGIN_FAILED");
        assertThat(filter.cursorSeq()).isNull();
    }

    @Test
    void categoryFilterExpandsToAllItsEventTypes() {
        service.list(UserActivityQuery.builder().categories(Set.of(ActivityCategory.AUTH)).build(), admin);

        assertThat(capturedFilter().eventTypes()).containsExactly(
                "LOGIN", "LOGIN_FAILED", "LOGOUT", "SESSION_EXPIRED", "ACCESS_DENIED");
    }

    @Test
    void regularUserIsNotAllowedToReadTheJournal() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().userId("admin").build(), member))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("administrators and auditors only");
        verify(repository, org.mockito.Mockito.never()).findEvents(any(), anyInt());
    }

    @Test
    void auditorKeepsRequestedFilters() {
        service.list(UserActivityQuery.builder().userId("alice").eventTypes(Set.of("SECRET_VIEW")).build(),
                user("audit", GlobalRole.AUDITOR, null));

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.userId()).isEqualTo("alice");
        assertThat(filter.eventTypes()).containsExactly("SECRET_VIEW");
    }

    @Test
    void anonymousViewerIsRejected() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().build(), null))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void regularUserCannotExportOrReadSummary() {
        assertThatThrownBy(() -> service.export(UserActivityQuery.builder().build(), member))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.summary(member)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.summary(null)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void adminExportReadsUpToExportLimit() {
        service.export(UserActivityQuery.builder().build(), admin);

        verify(repository).findEvents(any(), org.mockito.ArgumentMatchers.eq(UserActivityQueryService.EXPORT_LIMIT));
    }

    @Test
    void unknownEventTypeIsRejected() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().eventTypes(Set.of("NOT_A_TYPE")).build(), admin))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void nextCursorPointsAfterTheLastReturnedItem() {
        when(repository.findEvents(any(), anyInt())).thenReturn(List.of(event(30), event(20), event(10)));

        UserActivityPage page = service.list(UserActivityQuery.builder().limit(2).build(), admin);

        assertThat(page.items()).extracting(UserActivityEventEntity::getSeq).containsExactly(30L, 20L);
        assertThat(page.nextCursor()).isNotNull();
        assertThat(UserActivityCursor.decode(page.nextCursor()).seq()).isEqualTo(20L);
    }

    @Test
    void lastPageHasNoCursor() {
        when(repository.findEvents(any(), anyInt())).thenReturn(List.of(event(30), event(20)));

        assertThat(service.list(UserActivityQuery.builder().limit(2).build(), admin).nextCursor()).isNull();
    }

    @Test
    void cursorIsPassedDownAsTimeAndSequence() {
        service.list(UserActivityQuery.builder().cursor(UserActivityCursor.encode(NOW, 77)).build(), admin);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.cursorTime()).isEqualTo(NOW);
        assertThat(filter.cursorSeq()).isEqualTo(77L);
    }

    @Test
    void malformedCursorIsRejected() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().cursor("not-a-cursor").build(), admin))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void summaryForAdminListsDisabledCategoriesAndFailedWrites() {
        when(writer.failedCount()).thenReturn(5L);
        when(writer.pendingCount()).thenReturn(2);
        when(repository.countEvents(any())).thenReturn(11L);
        for (ActivityCategory category : ActivityCategory.values()) {
            boolean enabled = category != ActivityCategory.ASSISTANT;
            when(settings.get(category)).thenReturn(new CategorySettings(category, enabled, 90, false, false, enabled, 90, true));
        }

        UserActivitySummary summary = service.summary(admin);

        assertThat(summary.countsAvailable()).isTrue();
        assertThat(summary.disabledCategories()).containsExactly("assistant");
        assertThat(summary.failedWrites()).isEqualTo(5L);
        // не записанное с первого раза — не потерянное: два события всё ещё ждут хранилища
        assertThat(summary.pendingWrites()).isEqualTo(2L);
        assertThat(summary.categories()).hasSize(ActivityCategory.values().length);
        assertThat(summary.failedLogins24h()).isEqualTo(11L);
        assertThat(summary.scheduled24h()).isEqualTo(11L);
    }

    // таблица журнала не читается: сводка отвечает счётчиками доставки, список и выгрузка — отказом с кодом журнала
    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void unreadableJournalDegradesTheSummaryAndRejectsListAndExportWithTheJournalCode(CapturedOutput output) {
        when(writer.failedCount()).thenReturn(5L);
        when(writer.pendingCount()).thenReturn(2);
        org.mockito.Mockito.doThrow(new InvalidDataAccessResourceUsageException("Table \"user_activity_events\" not found"))
                .when(repository).countEvents(any());
        org.mockito.Mockito.doThrow(new InvalidDataAccessResourceUsageException("Table \"user_activity_events\" not found"))
                .when(repository).findEvents(any(), anyInt());

        UserActivitySummary summary = service.summary(admin);

        // счётчики за сутки и категории неизвестны — прочерки, а не нули
        assertThat(summary.countsAvailable()).isFalse();
        assertThat(summary.total24h()).isNull();
        assertThat(summary.failedLogins24h()).isNull();
        assertThat(summary.scheduled24h()).isNull();
        assertThat(summary.disabledCategories()).isNull();
        assertThat(summary.categories()).isEmpty();
        // состояние доставки — из памяти писателя: страница показывает, сколько ждёт хранилища
        assertThat(summary.failedWrites()).isEqualTo(5L);
        assertThat(summary.pendingWrites()).isEqualTo(2L);
        assertThat(summary.lostWrites()).isZero();

        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().build(), admin))
                .isInstanceOf(JournalUnavailableException.class)
                .hasMessage(JournalUnavailableException.READ_MESSAGE);
        assertThatThrownBy(() -> service.export(UserActivityQuery.builder().build(), admin))
                .isInstanceOf(JournalUnavailableException.class);
        // отказ повторяется на каждом чтении: одна строка в журнале приложения, без стектрейса
        assertThat(output).contains("user_activity_summary_unreadable").contains("user_activity_journal_unreadable")
                .doesNotContain("InvalidDataAccessResourceUsageException");
    }

    private UserActivityEventFilter capturedFilter() {
        ArgumentCaptor<UserActivityEventFilter> captor = ArgumentCaptor.forClass(UserActivityEventFilter.class);
        verify(repository).findEvents(captor.capture(), anyInt());
        return captor.getValue();
    }

    private static UserActivityEventEntity event(long seq) {
        return UserActivityEventEntity.builder().seq(seq).occurredAt(NOW).userId("u").usernameSnapshot("u")
                .eventType(UserActivityType.LOGIN).action("auth.login").result(ActivityResult.SUCCESS).build();
    }

    private static User user(String username, GlobalRole globalRole, TeamRole teamRole) {
        return User.builder().username(username).displayName(username).enabled(true)
                .globalRole(globalRole).teamRole(teamRole).build();
    }
}
