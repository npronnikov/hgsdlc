package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityRepository;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Чтение журнала на JDBC — на базе, где нет ни одной таблицы платформы (так выглядит отдельная
 * база аудита): фильтры, листание по номеру и по курсору, порции очистки и удаление со ссылками,
 * поиск по идентификатору сущности — по объекту события и по ссылкам из details.
 */
class JdbcUserActivityRepositoryIntegrationTest {

    private static final Instant T0 = Instant.parse("2026-11-23T10:00:00Z");
    private static final UUID FIRST_PROJECT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID SECOND_PROJECT = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private JournalStores.Fresh fresh;
    private JdbcUserActivityRepository repository;
    private UserActivityEvent aliceLogin;
    private UserActivityEvent bobProject;
    private UserActivityEvent carolLogin;
    private UserActivityEvent aliceDenied;
    private UserActivityEvent daveExport;
    /** Счётчик событий, записанных внутри теста: каждое новое позже прежних. */
    private int appended;

    @BeforeEach
    void journal() throws Exception {
        fresh = JournalStores.freshH2();
        repository = new JdbcUserActivityRepository(fresh.jdbc(), fresh.jdbc(), new TestStoreTransactions(fresh.dataSource()));
        aliceLogin = event("alice", UserActivityType.LOGIN, "auth.login", "auth_session", "s-1", "Сессия входа", FIRST_PROJECT,
                ActivityResult.SUCCESS, "203.0.113.1", T0);
        bobProject = event("bob", UserActivityType.USER_MUTATION, "projects.update", "project", "proj-1", "Billing service",
                FIRST_PROJECT, ActivityResult.SUCCESS, "203.0.113.2", T0.plusSeconds(1));
        carolLogin = event("carol", UserActivityType.LOGIN, "auth.login", "auth_session", "s-3", "Сессия входа", SECOND_PROJECT,
                ActivityResult.SUCCESS, "203.0.113.3", T0.plusSeconds(2));
        aliceDenied = event("alice", UserActivityType.LOGIN_FAILED, "auth.login", "auth_session", "s-4", "Сессия входа", null,
                ActivityResult.DENIED, "203.0.113.4", T0.plusSeconds(3));
        daveExport = event("dave", UserActivityType.EXPORT, "user_activity.export.csv", "user_activity", "user_activity",
                "Quarterly report", null, ActivityResult.SUCCESS, "203.0.113.5", T0.plusSeconds(4));
        fresh.store().append(List.of(aliceLogin, bobProject, carolLogin, aliceDenied, daveExport));
        // временем записи строки ведает база (сейчас); посеву нужно прошлое — время самого события
        for (UserActivityEvent event : List.of(aliceLogin, bobProject, carolLogin, aliceDenied, daveExport)) {
            storedAt(event.occurredAt(), event);
        }
    }

    /** Время записи переносится назад соединением владельца: в журнале его ставит база, адаптер его не пишет. */
    private void storedAt(Instant storedAt, UserActivityEvent... events) {
        for (UserActivityEvent event : events) {
            fresh.jdbc().update("UPDATE audit.user_activity_events SET stored_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(storedAt, ZoneOffset.UTC), event.id());
        }
    }

    @AfterEach
    void close() {
        fresh.close();
    }

    @Test
    void filtersNarrowTheSelectionByEveryField() {
        assertThat(ids(repository.findEvents(filter("alice", null, null, null, null, null, null, null, null), 50)))
                .containsExactlyInAnyOrder(aliceDenied.id(), aliceLogin.id());
        assertThat(ids(repository.findEvents(filter(null, List.of("LOGIN"), null, null, null, null, null, null, null), 50)))
                .containsExactlyInAnyOrder(carolLogin.id(), aliceLogin.id());
        assertThat(ids(repository.findEvents(filter(null, null, FIRST_PROJECT, null, null, null, null, null, null), 50)))
                .containsExactlyInAnyOrder(bobProject.id(), aliceLogin.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, "project", null, null, null, null, null), 50)))
                .containsExactly(bobProject.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, "proj-1", null, null, null, null), 50)))
                .containsExactly(bobProject.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, ActivityResult.DENIED, null, null, null), 50)))
                .containsExactly(aliceDenied.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, T0.plusSeconds(1), T0.plusSeconds(3), null), 50)))
                .containsExactlyInAnyOrder(aliceDenied.id(), carolLogin.id(), bobProject.id());
        // пустые поля фильтра не применяются
        assertThat(repository.findEvents(new UserActivityEventFilter("  ", List.of(), null, "", "  ", null, null, null, "  ", null, null), 50))
                .hasSize(5);
        assertThat(repository.countEvents(new UserActivityEventFilter("alice", null, null, null, null, null, null, null, null, null, null)))
                .isEqualTo(2);
    }

    @Test
    void searchIgnoresCaseAndLooksThroughActionEntityUserAndIp() {
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "QUARTERLY"), 50)))
                .containsExactly(daveExport.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "proj-1"), 50)))
                .containsExactly(bobProject.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "CAROL"), 50)))
                .containsExactly(carolLogin.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "203.0.113.5"), 50)))
                .containsExactly(daveExport.id());
        assertThat(repository.countEvents(filter(null, null, null, null, null, null, null, null, "update"))).isEqualTo(1);
    }

    /** Шаблонные знаки текста поиска — буквальные: «%» не разворачивает поиск на весь журнал, «_» не заменяет любой знак. */
    @Test
    void wildcardSignsOfTheSearchTextAreLiteral() throws Exception {
        UserActivityEvent underscore = event("erin", UserActivityType.USER_MUTATION, "runs.create", "run", "run_abc",
                "Pipeline run", null, ActivityResult.SUCCESS, "203.0.113.6", T0.plusSeconds(10));
        UserActivityEvent anySign = event("erin", UserActivityType.USER_MUTATION, "runs.create", "run", "runXabc",
                "Pipeline run", null, ActivityResult.SUCCESS, "203.0.113.6", T0.plusSeconds(11));
        UserActivityEvent percent = event("erin", UserActivityType.USER_MUTATION, "runs.create", "run", "pct%name",
                "Pipeline run", null, ActivityResult.SUCCESS, "203.0.113.6", T0.plusSeconds(12));
        fresh.store().append(List.of(underscore, anySign, percent));

        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "run_abc"), 50)))
                .containsExactly(underscore.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "%"), 50)))
                .containsExactly(percent.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "runXabc"), 50)))
                .containsExactly(anySign.id());
        assertThat(repository.countEvents(filter(null, null, null, null, null, null, null, null, "run_abc"))).isEqualTo(1);
    }

    @Test
    void newestComeFirstAndTheCursorSelectsOnlyWhatIsOlder() {
        List<UserActivityEventEntity> all = repository.findEvents(nothing(), 50);
        assertThat(all).extracting(UserActivityEventEntity::getOccurredAt).isEqualTo(List.of(
                T0.plusSeconds(4), T0.plusSeconds(3), T0.plusSeconds(2), T0.plusSeconds(1), T0));
        UserActivityEventEntity middle = all.get(2);

        assertThat(ids(repository.findEvents(nothing(), 2))).containsExactly(daveExport.id(), aliceDenied.id());
        UserActivityEventFilter after = new UserActivityEventFilter(null, null, null, null, null, null, null, null, null,
                middle.getOccurredAt(), middle.getSeq());
        assertThat(ids(repository.findEvents(after, 50))).containsExactly(bobProject.id(), aliceLogin.id());
    }

    @Test
    void pageByNumberIsAWindowOfTheSameOrderWithTheSizeOfTheWholeSelection() {
        assertThat(ids(repository.findEvents(nothing(), 1, 2))).containsExactly(aliceDenied.id(), carolLogin.id());
        assertThat(ids(repository.findEvents(nothing(), 0, 5))).hasSize(5);
        assertThat(repository.findEvents(nothing(), 10, 5)).isEmpty();
        assertThat(ids(repository.findEvents(filter("alice", null, null, null, null, null, null, null, null), 1, 1)))
                .containsExactly(aliceLogin.id());
        assertThat(repository.countEvents(nothing())).isEqualTo(5);
    }

    // читатель факта получает те же строки в том же порядке и окне, что полный читатель, но заполнены у них
    // только столбцы факта: контекст, данные и служебные столбцы из базы не выбраны
    @Test
    void factsAreTheSameRowsWithOnlyTheFactColumnsFilled() {
        List<UserActivityEventEntity> whole = repository.findEvents(nothing(), 50);

        List<UserActivityEventEntity> facts = repository.findFacts(nothing(), 50);

        assertThat(seqs(facts)).isEqualTo(seqs(whole)).hasSize(5);
        for (int i = 0; i < facts.size(); i++) {
            UserActivityEventEntity fact = facts.get(i);
            UserActivityEventEntity event = whole.get(i);
            assertThat(fact.getSeq()).isEqualTo(event.getSeq());
            assertThat(fact.getOccurredAt()).isEqualTo(event.getOccurredAt());
            assertThat(fact.getEventType()).isEqualTo(event.getEventType());
            assertThat(fact.getAction()).isEqualTo(event.getAction());
            assertThat(fact.getResult()).isEqualTo(event.getResult());
            assertThat(event.getStatusCode()).isEqualTo(200);
            assertThat(fact.getStatusCode()).isEqualTo(200);
            // актёр, объект, адрес, текст с названием ресурса, данные и корреляция — в полном чтении заполнены
            assertThat(event.getUserId()).isNotBlank();
            assertThat(event.getEntityTitleSnapshot()).isNotBlank();
            assertThat(event.getDetailsJson()).isNotBlank();
            assertThat(event.getIp()).isNotBlank();
            // в строке факта их нет
            assertThat(fact.getId()).isNull();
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
            assertThat(fact.getRequestId()).isNull();
            assertThat(fact.getOnBehalfOf()).isNull();
            assertThat(fact.getSessionId()).isNull();
            assertThat(fact.getAuthMethod()).isNull();
            assertThat(fact.getSourceNode()).isNull();
            assertThat(fact.getErrorMessage()).isNull();
            assertThat(fact.getDetailsJson()).isNull();
            assertThat(fact.getErrorCode()).isNull();
            assertThat(fact.isScheduled()).isFalse();
            assertThat(fact.getCoalesceCount()).isZero();
            assertThat(fact.getSchemaVersion()).isZero();
        }
        // окно, порядок и курсор листания — те же, что у полного чтения
        assertThat(seqs(repository.findFacts(nothing(), 2))).isEqualTo(seqs(repository.findEvents(nothing(), 2)));
        assertThat(seqs(repository.findFacts(nothing(), 1, 2))).isEqualTo(seqs(repository.findEvents(nothing(), 1, 2)));
        assertThat(seqs(repository.findFacts(nothing(), 10, 5))).isEmpty();
        UserActivityEventFilter after = new UserActivityEventFilter(null, null, null, null, null, null, null, null, null,
                whole.get(2).getOccurredAt(), whole.get(2).getSeq());
        assertThat(seqs(repository.findFacts(after, 50))).isEqualTo(seqs(repository.findEvents(after, 50)));
        // фильтры самого события — тип, результат, время — у факта работают так же
        UserActivityEventFilter failedOnly = filter(null, null, null, null, null, ActivityResult.DENIED, T0, T0.plusSeconds(5), null);
        assertThat(seqs(repository.findFacts(failedOnly, 50))).isEqualTo(seqs(repository.findEvents(failedOnly, 50)));
        assertThat(repository.findFacts(failedOnly, 50)).extracting(UserActivityEventEntity::getResult)
                .containsExactly(ActivityResult.DENIED);
    }

    // ветки выборки (объект события или ссылка из details) читают факт теми же столбцами: строки те же, что у полного чтения
    @Test
    void factQueryThroughReferenceBranchesReadsTheSameRows() {
        UUID gate = UUID.randomUUID();
        appended("gate", gate.toString(), SECOND_PROJECT, "req-1", Map.of("decision", "approved"));
        appended("run", "r-1", FIRST_PROJECT, "req-1", Map.of("schedule_id", "sch-1", "gate_id", gate.toString()));
        UserActivityEventFilter byEntity = filter(null, null, null, null, gate.toString(), null, null, null, null);
        UserActivityEventFilter bySearch = filter(null, null, null, null, null, null, null, null, gate.toString());

        assertThat(ids(repository.findEvents(byEntity, 50))).hasSize(2);
        assertThat(seqs(repository.findFacts(byEntity, 50))).isEqualTo(seqs(repository.findEvents(byEntity, 50)));
        assertThat(seqs(repository.findFacts(bySearch, 50))).isEqualTo(seqs(repository.findEvents(bySearch, 50)));
        for (UserActivityEventEntity fact : repository.findFacts(byEntity, 50)) {
            assertThat(fact.getAction()).isEqualTo("run.stage_changed");
            assertThat(fact.getUserId()).isNull();
            assertThat(fact.getEntityId()).isNull();
            assertThat(fact.getDetailsJson()).isNull();
        }
    }

    @Test
    void expiredAndOldestIdsComeInChunks() {
        assertThat(repository.findExpiredIds(List.of(UserActivityType.LOGIN), T0.plusSeconds(3), 50))
                .containsExactly(aliceLogin.id(), carolLogin.id());
        assertThat(repository.findExpiredIds(List.of(UserActivityType.LOGIN), T0.plusSeconds(3), 1))
                .containsExactly(aliceLogin.id());
        assertThat(repository.findExpiredIds(List.of(UserActivityType.EXPORT), T0.plusSeconds(3), 50)).isEmpty();
        assertThat(repository.findOldestIds(T0.plusSeconds(10), 2)).containsExactly(aliceLogin.id(), bobProject.id());
        assertThat(repository.countAll()).isEqualTo(5);
        assertThat(repository.findAllById(List.of())).isEmpty();
        assertThat(repository.findAllById(List.of(aliceLogin.id(), daveExport.id())))
                .extracting(UserActivityEventEntity::getId).containsExactlyInAnyOrder(aliceLogin.id(), daveExport.id());
    }

    // срок хранения считают от момента записи строки (stored_at), а не от времени события; occurred_at остаётся
    // порядком архива: переполнение удаляет первыми старейшие по времени события среди записанных давно
    @Test
    void retentionCountsFromTheStoringTimeNotFromTheEventTime() {
        // событие произошло давно, а записано только что (доставка с задержкой): срок его ещё не истёк
        UserActivityEvent late = event("late", UserActivityType.LOGIN, "auth.login", "auth_session", "s-late", null, null,
                ActivityResult.SUCCESS, "203.0.113.9", T0.minusSeconds(3_600));
        fresh.store().append(List.of(late));
        assertThat(repository.findExpiredIds(List.of(UserActivityType.LOGIN), T0.plusSeconds(3), 50))
                .containsExactly(aliceLogin.id(), carolLogin.id());
        assertThat(repository.findOldestIds(T0.plusSeconds(10), 50)).containsExactly(
                aliceLogin.id(), bobProject.id(), carolLogin.id(), aliceDenied.id(), daveExport.id());

        // записано задолго до границы — истёкло, и уходит первым: его время события самое старое
        storedAt(T0.minusSeconds(1_800), late);
        assertThat(repository.findExpiredIds(List.of(UserActivityType.LOGIN), T0.plusSeconds(3), 50))
                .containsExactly(aliceLogin.id(), carolLogin.id(), late.id());
        assertThat(repository.findOldestIds(T0.plusSeconds(10), 2)).containsExactly(late.id(), aliceLogin.id());
        // время записи читается вместе со строкой
        assertThat(repository.findAllById(List.of(late.id()))).singleElement()
                .extracting(UserActivityEventEntity::getStoredAt).isEqualTo(T0.minusSeconds(1_800));
    }


    @Test
    void deletionReportsTheRemovedPeriodAndTakesTheReferencesAlong() {
        long before = repository.countAll();

        PurgedRows purged = repository.deleteByIdIn(List.of(carolLogin.id(), daveExport.id()));

        assertThat(purged.rows()).isEqualTo(2);
        assertThat(purged.oldest()).isEqualTo(T0.plusSeconds(2));
        assertThat(purged.newest()).isEqualTo(T0.plusSeconds(4));
        assertThat(repository.countAll()).isEqualTo(before - 2);
        // ссылки удалённых строк уходят каскадом: ссылок без своей строки нет
        assertThat(fresh.jdbc().queryForObject("select count(*) from audit.user_activity_event_refs r"
                + " where not exists (select 1 from audit.user_activity_events e where e.seq = r.seq)", Long.class)).isZero();
        assertThat(repository.deleteByIdIn(List.of())).isEqualTo(PurgedRows.EMPTY);
        assertThat(repository.countAll()).isEqualTo(before - 2);
    }

    // идентификатор — объект события или только назван в details: фильтр находит и те, и другие события
    @Test
    void entityIdFindsTheEventWhereItIsTheObjectAndThoseThatOnlyNameIt() {
        UUID gate = UUID.randomUUID();
        UserActivityEvent decision = appended("gate", gate.toString(), SECOND_PROJECT, "req-1", Map.of("decision", "approved"));
        UserActivityEvent stage = appended("run", "r-1", FIRST_PROJECT, "req-1",
                Map.of("schedule_id", "sch-1", "gate_id", gate.toString()));

        assertThat(ids(repository.findEvents(filter(null, null, null, null, gate.toString(), null, null, null, null), 50)))
                .containsExactlyInAnyOrder(decision.id(), stage.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, "sch-1", null, null, null, null), 50)))
                .containsExactly(stage.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, "r-1", null, null, null, null), 50)))
                .containsExactly(stage.id());
        assertThat(repository.findEvents(filter(null, null, null, null, "no-such-id", null, null, null, null), 50)).isEmpty();
        // значение фильтра обрезается по краям
        assertThat(ids(repository.findEvents(filter(null, null, null, null, "  " + gate + "  ", null, null, null, null), 50)))
                .hasSize(2);
        assertThat(repository.countEvents(filter(null, null, null, null, gate.toString(), null, null, null, null))).isEqualTo(2);
    }

    // тип относится к паре целиком: объект события этого типа или ссылка этого типа
    @Test
    void entityTypeNarrowsTheIdentifierToThePair() {
        UUID gate = UUID.randomUUID();
        UserActivityEvent decision = appended("gate", gate.toString(), null, "req-1", Map.of("decision", "approved"));
        UserActivityEvent stage = appended("run", "r-1", null, "req-1",
                Map.of("schedule_id", "sch-1", "gate_id", gate.toString()));
        UserActivityEvent otherRun = appended("run", "r-2", null, "req-1", Map.of("gate_id", "other-gate"));

        // объект-гейт и ссылка-гейт; запуск, который только называет гейт, парой «run + гейт» не находится
        assertThat(ids(repository.findEvents(filter(null, null, null, "gate", gate.toString(), null, null, null, null), 50)))
                .containsExactly(stage.id(), decision.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, "run", gate.toString(), null, null, null, null), 50))).isEmpty();
        assertThat(ids(repository.findEvents(filter(null, null, null, "schedule", "sch-1", null, null, null, null), 50)))
                .containsExactly(stage.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, "run", "r-1", null, null, null, null), 50))).containsExactly(stage.id());
        // один тип — прежний смысл: объект события этого типа
        assertThat(ids(repository.findEvents(filter(null, null, null, "run", null, null, null, null, null), 50)))
                .containsExactly(otherRun.id(), stage.id());
        assertThat(repository.countEvents(filter(null, null, null, "gate", gate.toString(), null, null, null, null))).isEqualTo(2);
    }

    // слово-идентификатор в поиске находит событие, где сущность названа только в details; по request_id находится событие запроса
    @Test
    void searchByAnIdentifierFindsReferencesAndByRequestIdFindsTheRequest() {
        UUID conversation = UUID.randomUUID();
        UserActivityEvent decided = appended("assistant_proposal", "p-9", null, "req-77",
                Map.of("conversation_id", conversation.toString(), "decision", "accepted"));
        UserActivityEvent asked = appended("conversation", "c-1", null, "req-77", Map.of("stream", true));

        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, conversation.toString()), 50)))
                .containsExactly(decided.id());
        // поиск по request_id — подстрокой, как прочие колонки
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "req-77"), 50)))
                .containsExactlyInAnyOrder(decided.id(), asked.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "REQ-77"), 50)))
                .containsExactlyInAnyOrder(decided.id(), asked.id());
        // точное совпадение ссылки учитывает регистр: в колонках строки идентификатор не лежит
        assertThat(repository.findEvents(filter(null, null, null, null, null, null, null, null,
                conversation.toString().toUpperCase(Locale.ROOT)), 50)).isEmpty();
        assertThat(repository.countEvents(filter(null, null, null, null, null, null, null, null, conversation.toString()))).isEqualTo(1);
        // страница по номеру — та же выборка, новые сверху
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "req-77"), 50)))
                .containsExactly(asked.id(), decided.id());
        assertThat(ids(repository.findEvents(filter(null, null, null, null, null, null, null, null, "req-77"), 1, 1)))
                .containsExactly(decided.id());
    }

    /** Событие, записанное адаптером следом за исходными, — со ссылками из details. */
    private UserActivityEvent appended(String entityType, String entityId, UUID projectId, String requestId,
                                       Map<String, Object> details) {
        UserActivityEvent event = new UserActivityEvent(null, UUID.randomUUID(), T0.plusSeconds(30 + appended++), "erin", "Erin",
                "USER_MUTATION", "run.stage_changed", entityType, entityId, "Title", projectId, "SUCCESS", null, "203.0.113.9",
                "UA/1", "POST", "/api/x", requestId, 200, "system", false, 1, details, "sess-9", "session", "node-1", null);
        fresh.store().append(List.of(event));
        return event;
    }

    private static List<UUID> ids(List<UserActivityEventEntity> events) {
        return events.stream().map(UserActivityEventEntity::getId).toList();
    }

    /** Номера строк — в порядке выборки: строка факта узнаваема только по ним, идентификатора у неё нет. */
    private static List<Long> seqs(List<UserActivityEventEntity> events) {
        return events.stream().map(UserActivityEventEntity::getSeq).toList();
    }

    private static UserActivityEventFilter nothing() {
        return filter(null, null, null, null, null, null, null, null, null);
    }

    private static UserActivityEventFilter filter(String userId, List<String> types, UUID projectId, String entityType, String entityId,
                                                  ActivityResult result, Instant from, Instant to, String search) {
        return new UserActivityEventFilter(userId, types, projectId, entityType, entityId, result, from, to, search, null, null);
    }

    private static UserActivityEvent event(String userId, UserActivityType type, String action, String entityType, String entityId,
                                           String title, UUID projectId, ActivityResult result, String ip, Instant occurredAt) {
        return new UserActivityEvent(null, UUID.randomUUID(), occurredAt, userId, userId, type.name(), action, entityType, entityId, title,
                projectId, result.name(), null, ip, "UA/1", "POST", "/api/x", "req-1", 200, "system", true, 3,
                Map.of("attempt", 2), "s-9", "session", "node-1", null);
    }
}
