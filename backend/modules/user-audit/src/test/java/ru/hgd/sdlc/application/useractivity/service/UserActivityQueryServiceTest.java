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
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.JournalUnavailableException;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.intThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class UserActivityQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-23T10:15:30Z");

    private final UserActivityRepository repository = mock(UserActivityRepository.class);
    private final UserActivitySettingsCache settings = mock(UserActivitySettingsCache.class);
    private final UserActivityWriter writer = mock(UserActivityWriter.class);
    private final ClockPort clock = mock(ClockPort.class);
    private final UserActivityQueryService service = new UserActivityQueryService(repository, settings, writer, clock);
    /** Хранилище, умеющее выбирать столбцы, — читателю факта оно отдаёт сразу только их, как JDBC-адаптер журнала. */
    private final UserActivityRepository selecting = mock(UserActivityRepository.class,
            withSettings().extraInterfaces(UserActivityFacts.ColumnReader.class));
    private final UserActivityQueryService serviceOfSelectingStore =
            new UserActivityQueryService(selecting, settings, writer, clock);

    private final User admin = user("admin", GlobalRole.ADMIN, null);
    private final User auditor = user("audit", GlobalRole.AUDITOR, null);
    private final User member = user("bob", null, TeamRole.DEV);

    @BeforeEach
    void setUp() {
        when(clock.now()).thenReturn(NOW);
    }

    @Test
    void auditorListKeepsRequestedFilters() {
        service.list(UserActivityQuery.builder().userId("alice").eventTypes(Set.of("LOGIN", "login_failed")).build(), auditor);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.userId()).isEqualTo("alice");
        assertThat(filter.eventTypes()).containsExactlyInAnyOrder("LOGIN", "LOGIN_FAILED");
        assertThat(filter.cursorSeq()).isNull();
    }

    // администратору виден факт записи: отбор по пользователю, проекту, сущности и поиском отвечает на вопрос
    // «кто и над чем» и обходил бы маскировку строк выборкой — закрыт до чтения журнала
    @Test
    void adminCannotSelectByUserProjectEntityOrSearch() {
        List<UserActivityQuery> contextFilters = List.of(
                UserActivityQuery.builder().userId("alice").build(),
                UserActivityQuery.builder().projectId(UUID.randomUUID()).build(),
                UserActivityQuery.builder().entityType("run").build(),
                UserActivityQuery.builder().entityId("42").build(),
                UserActivityQuery.builder().search("alice").build());
        for (UserActivityQuery query : contextFilters) {
            assertThatThrownBy(() -> service.list(query, admin))
                    .isInstanceOf(ForbiddenException.class)
                    .hasMessage("Journal filters by user, project, entity and search are available to auditors only");
            assertThatThrownBy(() -> service.export(query, admin)).isInstanceOf(ForbiddenException.class);
            // и у хранилища, умеющего выбирать столбцы: отказ раньше любого чтения — полного и по столбцам факта
            assertThatThrownBy(() -> serviceOfSelectingStore.list(query, admin)).isInstanceOf(ForbiddenException.class);
            assertThatThrownBy(() -> serviceOfSelectingStore.export(query, admin)).isInstanceOf(ForbiddenException.class);
        }
        verify(repository, org.mockito.Mockito.never()).findEvents(any(), anyInt());
        verify(repository, never()).findEvents(any(), anyInt(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt(), anyInt());
        verify(factsReader(), never()).findFacts(any(), anyInt());
        verify(factsReader(), never()).findFacts(any(), anyInt(), anyInt());
    }

    @Test
    void adminSelectsByTypeResultAndTime() {
        service.list(UserActivityQuery.builder().eventTypes(Set.of("LOGIN")).result(ActivityResult.FAILURE)
                .from(NOW.minusSeconds(60)).to(NOW).build(), admin);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.eventTypes()).containsExactly("LOGIN");
        assertThat(filter.result()).isEqualTo(ActivityResult.FAILURE);
        assertThat(filter.search()).isNull();
        assertThat(filter.userId()).isNull();
    }

    @Test
    void categoryFilterExpandsToAllItsEventTypes() {
        service.list(UserActivityQuery.builder().categories(Set.of(ActivityCategory.AUTH)).build(), admin);

        assertThat(capturedFilter().eventTypes()).containsExactly(
                "LOGIN", "LOGIN_FAILED", "LOGOUT", "ACCESS_DENIED");
    }

    @Test
    void regularUserIsNotAllowedToReadTheJournal() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().userId("admin").build(), member))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("administrators and auditors only");
        verify(repository, never()).findEvents(any(), anyInt());
        verify(repository, never()).findEvents(any(), anyInt(), anyInt());
    }

    @Test
    void auditorKeepsRequestedFilters() {
        service.list(UserActivityQuery.builder().userId("alice").eventTypes(Set.of("USER_MUTATION")).build(), auditor);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.userId()).isEqualTo("alice");
        assertThat(filter.eventTypes()).containsExactly("USER_MUTATION");
    }

    // администратор видит факт записи — время, класс действия, результат и HTTP-статус; кто, над чем, откуда,
    // что изменилось и служебные столбцы закрыты; исходное событие цело
    @Test
    void adminGetsTheFactOfAnEventWithoutContextAndData() {
        UserActivityEventEntity whole = fullEvent(30);
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(whole));

        UserActivityPage page = service.list(UserActivityQuery.builder().build(), admin);

        assertThat(page.masked()).isTrue();
        UserActivityEventEntity fact = page.items().get(0);
        assertThat(fact.getOccurredAt()).isEqualTo(NOW);
        assertThat(fact.getEventType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(fact.getAction()).isEqualTo("admin.user.created");
        assertThat(fact.getResult()).isEqualTo(ActivityResult.SUCCESS);
        // HTTP-статус — часть факта записи
        assertThat(fact.getStatusCode()).isEqualTo(201);
        // номер строки читается ради курсора следующей страницы
        assertThat(fact.getSeq()).isEqualTo(30L);
        // служебные столбцы в факт не входят: код ошибки, признак расписания, счётчик слияния и версия схемы
        assertThat(fact.getErrorCode()).isNull();
        assertThat(fact.isScheduled()).isFalse();
        assertThat(fact.getCoalesceCount()).isZero();
        assertThat(fact.getSchemaVersion()).isZero();
        assertThat(fact.getId()).isNull();
        // контекст и данные
        assertThat(fact.getUserId()).isNull();
        assertThat(fact.getUsernameSnapshot()).isNull();
        assertThat(fact.getEntityType()).isNull();
        assertThat(fact.getEntityId()).isNull();
        assertThat(fact.getEntityTitleSnapshot()).isNull();
        assertThat(fact.getProjectId()).isNull();
        assertThat(fact.getIp()).isNull();
        assertThat(fact.getUserAgent()).isNull();
        assertThat(fact.getHttpMethod()).isNull();
        assertThat(fact.getHttpPath()).isNull();
        assertThat(fact.getOnBehalfOf()).isNull();
        assertThat(fact.getRequestId()).isNull();
        assertThat(fact.getSessionId()).isNull();
        assertThat(fact.getAuthMethod()).isNull();
        assertThat(fact.getSourceNode()).isNull();
        assertThat(fact.getErrorMessage()).isNull();
        assertThat(fact.getDetailsJson()).isNull();
        assertThat(whole.getUserId()).isEqualTo("alice");
        assertThat(whole.getDetailsJson()).isEqualTo("{\"name\":\"alice\"}");
        assertThat(whole.isScheduled()).isTrue();
        assertThat(whole.getCoalesceCount()).isEqualTo(3);
    }

    // хранилище, умеющее выбирать столбцы, получает от читателя факта отдельный запрос только по ним —
    // а полный запрос не получает вовсе: скрытые столбцы не покидают базу
    @Test
    void maskedListIsReadByTheFactQueryOfTheStore() {
        when(factsReader().findFacts(any(), eq(0), anyInt())).thenReturn(List.of(fullEvent(30)));

        UserActivityPage page = serviceOfSelectingStore.list(UserActivityQuery.builder().build(), admin);

        assertThat(page.masked()).isTrue();
        // одна строка сверх лимита — узнать, есть ли следующая страница
        verify(factsReader()).findFacts(any(), eq(0), eq(51));
        verify(selecting, never()).findEvents(any(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt(), anyInt());
        // какой бы ни была строка из хранилища, читателю отдаётся только факт записи
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).getSeq()).isEqualTo(30L);
        assertThat(page.items().get(0).getStatusCode()).isEqualTo(201);
        assertThat(page.items().get(0).getUserId()).isNull();
        assertThat(page.items().get(0).getDetailsJson()).isNull();
    }

    @Test
    void maskedPageByNumberIsReadByTheFactQueryOfTheStore() {
        when(factsReader().findFacts(any(), anyInt(), anyInt())).thenReturn(List.of(fullEvent(30)));
        when(selecting.countEvents(any())).thenReturn(5L);

        UserActivityPage page = serviceOfSelectingStore.list(UserActivityQuery.builder().page(2).size(2).build(), admin);

        assertThat(page.masked()).isTrue();
        assertThat(page.total()).isEqualTo(5L);
        verify(factsReader()).findFacts(any(), eq(4), eq(2));
        verify(factsReader(), never()).findFacts(any(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt(), anyInt());
    }

    // аудитору хранилище отдаёт строку целиком: запрос факта ему не нужен
    @Test
    void auditorListIsReadByTheWholeRowQueryAndNeverByTheFactQuery() {
        UserActivityEventEntity whole = fullEvent(30);
        when(selecting.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(whole));

        UserActivityPage page = serviceOfSelectingStore.list(UserActivityQuery.builder().build(), auditor);

        assertThat(page.masked()).isFalse();
        assertThat(page.items()).containsExactly(whole);
        verify(selecting).findEvents(any(), eq(0), eq(51));
        verify(factsReader(), never()).findFacts(any(), anyInt());
        verify(factsReader(), never()).findFacts(any(), anyInt(), anyInt());
    }

    // листание читателя факта идёт по строкам факта: курсор следующей страницы построен по моменту и номеру строки
    // и передан в следующий запрос факта
    @Test
    void cursorOfAMaskedListIsBuiltFromFactRowsAndPassedToTheNextFactQuery() {
        when(factsReader().findFacts(any(), eq(0), anyInt()))
                .thenReturn(List.of(UserActivityFacts.of(fullEvent(30)), UserActivityFacts.of(fullEvent(20))));

        UserActivityPage page = serviceOfSelectingStore.list(UserActivityQuery.builder().limit(1).build(), admin);
        serviceOfSelectingStore.list(UserActivityQuery.builder().limit(1).cursor(page.nextCursor()).build(), admin);

        assertThat(page.items()).extracting(UserActivityEventEntity::getSeq).containsExactly(30L);
        assertThat(UserActivityCursor.decode(page.nextCursor()).seq()).isEqualTo(30L);
        ArgumentCaptor<UserActivityEventFilter> captor = ArgumentCaptor.forClass(UserActivityEventFilter.class);
        verify(factsReader(), times(2)).findFacts(captor.capture(), eq(0), eq(2));
        assertThat(captor.getValue().cursorSeq()).isEqualTo(30L);
        assertThat(captor.getValue().cursorTime()).isEqualTo(NOW);
    }

    // выгрузка читателя факта читается тем же запросом только по столбцам факта — каждую страницу,
    // и листание её страниц идёт по курсору, построенному из строки факта
    @Test
    void maskedExportIsReadByTheFactQueryPageAfterPage() {
        List<UserActivityEventEntity> page = List.copyOf(java.util.Collections.nCopies(500, UserActivityFacts.of(fullEvent(30))));
        when(factsReader().findFacts(any(), eq(0), anyInt())).thenReturn(page);

        UserActivityQueryService.UserActivityExport masked =
                serviceOfSelectingStore.export(UserActivityQuery.builder().build(), admin);
        assertThat(masked.masked()).isTrue();
        masked.nextPage();

        assertThat(masked.page()).hasSize(500).extracting(UserActivityEventEntity::getUserId).containsOnlyNulls();
        // полная страница — за ней читается следующая, запросом факта с курсором за последней строкой
        ArgumentCaptor<UserActivityEventFilter> captor = ArgumentCaptor.forClass(UserActivityEventFilter.class);
        verify(factsReader(), times(2)).findFacts(captor.capture(), eq(0), intThat(size -> size > 0 && size <= UserActivityQueryService.EXPORT_LIMIT));
        assertThat(captor.getAllValues().get(0).cursorSeq()).isNull();
        assertThat(captor.getAllValues().get(1).cursorSeq()).isEqualTo(30L);
        verify(selecting, never()).findEvents(any(), anyInt());
        verify(selecting, never()).findEvents(any(), anyInt(), anyInt());
    }

    @Test
    void auditorSeesTheWholeEvent() {
        UserActivityEventEntity whole = fullEvent(30);
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(whole));

        UserActivityPage page = service.list(UserActivityQuery.builder().build(), auditor);

        assertThat(page.masked()).isFalse();
        assertThat(page.items()).containsExactly(whole);
    }

    // карточка записи читается одной строкой по номеру — тем же правилом выборки, что список
    @Test
    void auditorCardIsTheWholeRowAndTheAdminCardIsReadByTheFactQuery() {
        UserActivityEventEntity whole = fullEvent(77);
        when(repository.findEventBySeq(77)).thenReturn(whole);
        assertThat(service.card(77, auditor)).isSameAs(whole);
        verify(repository, never()).findEvents(any(), anyInt());

        UserActivityEventEntity fact = event(77);
        when(factsReader().findFactBySeq(77)).thenReturn(fact);
        assertThat(serviceOfSelectingStore.card(77, admin)).isSameAs(fact);
        verify(selecting, never()).findEventBySeq(anyLong());
        verify(selecting, never()).findEvents(any(), anyInt());
    }

    // хранилище без выборки столбцов: читателю факта строка обрезается до факта, как в списке
    @Test
    void adminCardOfAStoreWithoutColumnSelectionIsCutToTheFact() {
        when(repository.findEventBySeq(9)).thenReturn(fullEvent(9));

        UserActivityEventEntity card = service.card(9, admin);

        assertThat(card.getUserId()).isNull();
        assertThat(card.getIp()).isNull();
        assertThat(card.getAction()).isEqualTo("admin.user.created");
        assertThat(card.getSeq()).isEqualTo(9);
    }

    @Test
    void cardIsRefusedWithoutTheRightAndIsNotFoundForAnUnknownRow() {
        assertThatThrownBy(() -> service.card(5, member)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.card(5, null)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.card(123, auditor)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> serviceOfSelectingStore.card(123, admin)).isInstanceOf(NotFoundException.class);
        // право проверяется раньше чтения: строку с номером 5 хранилище не искало
        verify(repository, never()).findEventBySeq(5L);
        verify(factsReader(), never()).findFactBySeq(5L);
    }

    // выбор субъектов отвечает на вопрос «кто» — это контекст: читателю факта он закрыт до любого чтения
    @Test
    void actorsAreListedToTheAuditorAloneWithinTheBounds() {
        service.actors(" ali ", 5, auditor);
        verify(repository).findActors("ali", 5);
        service.actors("  ", null, auditor);
        verify(repository).findActors(null, UserActivityQueryService.ACTORS_DEFAULT_LIMIT);
        service.actors("a", 0, auditor);
        service.actors("a", 500, auditor);
        verify(repository).findActors("a", UserActivityQueryService.ACTORS_MAX_LIMIT);
        assertThatThrownBy(() -> service.actors("a".repeat(UserActivityQueryService.ACTOR_SEARCH_MAX_LENGTH + 1), 5, auditor))
                .isInstanceOf(ValidationException.class);
        service.actors("a".repeat(UserActivityQueryService.ACTOR_SEARCH_MAX_LENGTH), 5, auditor);

        assertThatThrownBy(() -> service.actors("a", 5, admin)).isInstanceOf(ForbiddenException.class)
                .hasMessage("Journal lookup of actors is available to auditors only");
        assertThatThrownBy(() -> serviceOfSelectingStore.actors("a", 5, admin)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.actors("a", 5, member)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.actors("a", 5, null)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void pageByNumberOfAnAdminIsMaskedToo() {
        when(repository.findEvents(any(), eq(0), eq(2))).thenReturn(List.of(fullEvent(30)));
        when(repository.countEvents(any())).thenReturn(5L);

        UserActivityPage page = service.list(UserActivityQuery.builder().page(0).size(2).build(), admin);

        assertThat(page.masked()).isTrue();
        assertThat(page.total()).isEqualTo(5L);
        assertThat(page.items()).extracting(UserActivityEventEntity::getUserId).containsOnlyNulls();
    }

    @Test
    void exportOfAnAdminIsMaskedAndOfAnAuditorIsNot() {
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(fullEvent(30)));

        UserActivityQueryService.UserActivityExport masked = service.export(UserActivityQuery.builder().build(), admin);
        UserActivityQueryService.UserActivityExport whole = service.export(UserActivityQuery.builder().build(), auditor);

        // выгрузка потоковая: страница коротче запрошенной — выборка кончилась, следующей страницы нет
        assertThat(masked.masked()).isTrue();
        assertThat(masked.overLimit()).isFalse();
        assertThat(masked.page()).extracting(UserActivityEventEntity::getUserId).containsOnlyNulls();
        assertThat(masked.nextPage()).isEmpty();
        assertThat(whole.masked()).isFalse();
        assertThat(whole.page()).extracting(UserActivityEventEntity::getUserId).containsExactly("alice");
    }

    // признак превышения предела выгрузки — наличие строки за пределом, а не число строк выборки: её не считают
    @Test
    void exportLimitIsAskedAsTheExistenceOfARowBeyondTheLimit() {
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(fullEvent(30)));
        when(repository.exceeds(any(), eq(10_000L))).thenReturn(true);

        assertThat(service.export(UserActivityQuery.builder().build(), admin).overLimit()).isTrue();
        assertThat(service.export(UserActivityQuery.builder().build(), auditor).overLimit()).isTrue();
        verify(repository, times(2)).exceeds(any(), eq(10_000L));
        verify(repository, never()).countEvents(any());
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

    // выгрузка читается страницами по курсору и останавливается на пределе строк: страниц ровно столько,
    // сколько нужно, чтобы набрать предел, и ни одной сверх; превышение предела известно до первой страницы
    @Test
    void adminExportReadsUpToExportLimit() {
        when(repository.exceeds(any(), eq(10_000L))).thenReturn(true);
        when(repository.findEvents(any(), eq(0), anyInt())).thenAnswer(call -> {
            List<UserActivityEventEntity> page = new java.util.ArrayList<>();
            for (int i = 0; i < (int) call.getArgument(2); i++) {
                page.add(fullEvent(30));
            }
            return page;
        });

        UserActivityQueryService.UserActivityExport export = service.export(UserActivityQuery.builder().build(), admin);
        int rows = export.page().size();
        while (!export.nextPage().isEmpty()) {
            rows += export.page().size();
        }

        assertThat(export.masked()).isTrue();
        assertThat(export.overLimit()).isTrue();
        assertThat(rows).isEqualTo(UserActivityQueryService.EXPORT_LIMIT);
        verify(repository, times(UserActivityQueryService.EXPORT_LIMIT / AuditJournalDefaults.Query.EXPORT_PAGE_SIZE))
                .findEvents(any(), eq(0), anyInt());
    }

    // неудачная выгрузка известна до чтения хранилища: неизвестный тип — отказ с кодом ошибки проверки
    @Test
    void unknownEventTypeIsRejectedOnExportBeforeTheStoreIsRead() {
        assertThatThrownBy(() -> service.export(UserActivityQuery.builder().eventTypes(Set.of("NOT_A_TYPE")).build(), admin))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Unknown event type: NOT_A_TYPE");

        verify(repository, never()).findEvents(any(), anyInt());
        verify(repository, never()).findEvents(any(), anyInt(), anyInt());
    }

    @Test
    void unknownEventTypeIsRejected() {
        assertThatThrownBy(() -> service.list(UserActivityQuery.builder().eventTypes(Set.of("NOT_A_TYPE")).build(), admin))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void nextCursorPointsAfterTheLastReturnedItem() {
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(event(30), event(20), event(10)));

        UserActivityPage page = service.list(UserActivityQuery.builder().limit(2).build(), admin);

        assertThat(page.items()).extracting(UserActivityEventEntity::getSeq).containsExactly(30L, 20L);
        assertThat(page.nextCursor()).isNotNull();
        assertThat(UserActivityCursor.decode(page.nextCursor()).seq()).isEqualTo(20L);
    }

    @Test
    void lastPageHasNoCursor() {
        when(repository.findEvents(any(), eq(0), anyInt())).thenReturn(List.of(event(30), event(20)));

        assertThat(service.list(UserActivityQuery.builder().limit(2).build(), admin).nextCursor()).isNull();
    }

    @Test
    void cursorIsPassedDownAsTimeAndSequence() {
        service.list(UserActivityQuery.builder().cursor(UserActivityCursor.encode(NOW, 77)).build(), admin);

        UserActivityEventFilter filter = capturedFilter();
        assertThat(filter.cursorTime()).isEqualTo(NOW);
        assertThat(filter.cursorSeq()).isEqualTo(77L);
    }

    // постраничное листание — как в списке запусков: окно строк по номеру и общее число строк выборки
    @Test
    void pageByNumberReadsItsWindowAndCountsTheSelection() {
        when(repository.findEvents(any(), eq(4), eq(2))).thenReturn(List.of(event(30), event(20)));
        when(repository.countEvents(any())).thenReturn(7L);

        UserActivityPage page = service.list(UserActivityQuery.builder().userId("alice").page(2).size(2).build(), auditor);

        assertThat(page.items()).extracting(UserActivityEventEntity::getSeq).containsExactly(30L, 20L);
        assertThat(page.total()).isEqualTo(7);
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
        // за страницей есть ещё строки: курсор ведёт со строки после последней на странице
        assertThat(UserActivityCursor.decode(page.nextCursor()).seq()).isEqualTo(20L);
        ArgumentCaptor<UserActivityEventFilter> captor = ArgumentCaptor.forClass(UserActivityEventFilter.class);
        verify(repository).findEvents(captor.capture(), eq(4), eq(2));
        assertThat(captor.getValue().userId()).isEqualTo("alice");
        assertThat(captor.getValue().cursorSeq()).isNull();
    }

    @Test
    void lastPageByNumberHasNoCursor() {
        when(repository.findEvents(any(), eq(4), eq(2))).thenReturn(List.of(event(30), event(20)));
        when(repository.countEvents(any())).thenReturn(4L);

        assertThat(service.list(UserActivityQuery.builder().page(2).size(2).build(), admin).nextCursor()).isNull();
    }

    @Test
    void pageWithoutRowsCountsAnEmptySelection() {
        when(repository.findEvents(any(), eq(20), eq(2))).thenReturn(List.of());
        when(repository.countEvents(any())).thenReturn(0L);

        UserActivityPage page = service.list(UserActivityQuery.builder().page(10).size(2).build(), admin);

        assertThat(page.items()).isEmpty();
        assertThat(page.total()).isZero();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void negativePageIsTheFirstOneAndSizeDefaultsToTheLimit() {
        service.list(UserActivityQuery.builder().page(-3).limit(7).build(), admin);

        verify(repository).findEvents(any(), eq(0), eq(7));
        verify(repository).countEvents(any());
    }

    @Test
    void sizeOfAPageIsCappedLikeTheCursorLimit() {
        service.list(UserActivityQuery.builder().page(0).size(9_999).build(), admin);

        verify(repository).findEvents(any(), eq(0), eq(200));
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
    }

    // таблица журнала не читается: сводка отвечает счётчиками доставки, список и выгрузка — отказом с кодом журнала
    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void unreadableJournalDegradesTheSummaryAndRejectsListAndExportWithTheJournalCode(CapturedOutput output) {
        when(writer.failedCount()).thenReturn(5L);
        when(writer.pendingCount()).thenReturn(2);
        org.mockito.Mockito.doThrow(new InvalidDataAccessResourceUsageException("Table \"audit.user_activity_events\" not found"))
                .when(repository).countEvents(any());
        org.mockito.Mockito.doThrow(new InvalidDataAccessResourceUsageException("Table \"audit.user_activity_events\" not found"))
                .when(repository).findEvents(any(), eq(0), anyInt());

        UserActivitySummary summary = service.summary(admin);

        // счётчики за сутки и категории неизвестны — прочерки, а не нули
        assertThat(summary.countsAvailable()).isFalse();
        assertThat(summary.total24h()).isNull();
        assertThat(summary.failedLogins24h()).isNull();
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
        verify(repository).findEvents(captor.capture(), eq(0), anyInt());
        return captor.getValue();
    }

    /** Запрос факта у хранилища, умеющего выбирать столбцы. */
    private UserActivityFacts.ColumnReader factsReader() {
        return (UserActivityFacts.ColumnReader) selecting;
    }

    private static UserActivityEventEntity event(long seq) {
        return UserActivityEventEntity.builder().seq(seq).occurredAt(NOW).userId("u").usernameSnapshot("u")
                .eventType(UserActivityType.LOGIN).action("auth.login").result(ActivityResult.SUCCESS).build();
    }

    /** Событие, у которого заполнено каждое поле: факт записи оставляет от него время, класс действия, результат и HTTP-статус. */
    private static UserActivityEventEntity fullEvent(long seq) {
        return UserActivityEventEntity.builder()
                .id(UUID.randomUUID()).seq(seq).occurredAt(NOW).schemaVersion(3)
                .userId("alice").usernameSnapshot("Alice")
                .eventType(UserActivityType.USER_MUTATION).action("admin.user.created")
                .entityType("user").entityId("42").entityTitleSnapshot("Alice").projectId(UUID.randomUUID())
                .result(ActivityResult.SUCCESS).errorCode("validation_failed").errorMessage("boom")
                .ip("10.0.0.1").userAgent("JUnit/1").httpMethod("POST").httpPath("/api/admin/users").statusCode(201)
                .onBehalfOf("bob").requestId("req-1").sessionId("s-1").authMethod("session").sourceNode("node-1")
                .scheduled(true).coalesceCount(3).detailsJson("{\"name\":\"alice\"}")
                .build();
    }

    private static User user(String username, GlobalRole globalRole, TeamRole teamRole) {
        return User.builder().username(username).displayName(username).enabled(true)
                .globalRole(globalRole).teamRole(teamRole).build();
    }
}
