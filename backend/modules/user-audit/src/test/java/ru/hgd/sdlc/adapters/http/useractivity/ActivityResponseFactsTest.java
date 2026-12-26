package ru.hgd.sdlc.adapters.http.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ActivityResponseFactsTest {

    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void listOfRecordsIsCountedWithoutKeepingTheContent() {
        ActivityResponseFacts.capture(request, List.of(new Item("a"), new Item("b")));

        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(2);
        assertThat(ActivityResponseFacts.createdId(request)).isNull();
    }

    @Test
    void pagedResponseIsCountedByItemsOrEvents() {
        ActivityResponseFacts.capture(request, new Paged(List.of(new Item("a"), new Item("b"), new Item("c")), null));
        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(3);

        MockHttpServletRequest events = new MockHttpServletRequest();
        ActivityResponseFacts.capture(events, new EventFeed(List.of(new Item("a"))));
        assertThat(ActivityResponseFacts.recordsNumber(events)).isEqualTo(1);
    }

    @Test
    void idOfTheCreatedEntityIsReadFromTheResponseBody() {
        ActivityResponseFacts.capture(request, new Created(java.util.UUID.fromString("00000000-0000-0000-0000-000000000042")));

        assertThat(ActivityResponseFacts.createdId(request)).isEqualTo("00000000-0000-0000-0000-000000000042");
        assertThat(ActivityResponseFacts.recordsNumber(request)).isNull();
    }

    /** Страница по номеру называет общее число записей выборки: сколько строк доступлено, а не только показано. */
    @Test
    void totalOfThePageIsReadWhenTheResponseNamesIt() {
        ActivityResponseFacts.capture(request, new NumberedPage(List.of(new Item("a"), new Item("b")), 1234L));
        assertThat(ActivityResponseFacts.total(request)).isEqualTo(1234L);
        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(2);

        // страница по курсору общее число не называет
        MockHttpServletRequest withoutTotal = new MockHttpServletRequest();
        ActivityResponseFacts.capture(withoutTotal, new Paged(List.of(new Item("a")), null));
        assertThat(ActivityResponseFacts.total(withoutTotal)).isNull();
    }

    @Test
    void runCreationResponseGivesRunId() {
        ActivityResponseFacts.capture(request,
                new RunCreated(java.util.UUID.fromString("00000000-0000-0000-0000-000000000042"), "created"));

        assertThat(ActivityResponseFacts.createdId(request)).isEqualTo("00000000-0000-0000-0000-000000000042");
    }

    @Test
    void mapResponseGivesItsIdAndSaveResponseGivesTheVersion() {
        ActivityResponseFacts.capture(request, java.util.Map.of("id", "profile-1", "name", "release"));

        assertThat(ActivityResponseFacts.createdId(request)).isEqualTo("profile-1");
        assertThat(ActivityResponseFacts.recordsNumber(request)).isNull();

        MockHttpServletRequest saved = new MockHttpServletRequest();
        ActivityResponseFacts.capture(saved, new Versioned("3.2.0"));
        assertThat(ActivityResponseFacts.version(saved)).isEqualTo("3.2.0");
        assertThat(ActivityResponseFacts.createdId(saved)).isNull();
    }

    @Test
    void scalarsAndEmptyBodiesGiveNoFacts() {
        ActivityResponseFacts.capture(request, "ok");
        ActivityResponseFacts.capture(request, 42);
        ActivityResponseFacts.capture(request, new Object());

        assertThat(ActivityResponseFacts.recordsNumber(request)).isNull();
        assertThat(ActivityResponseFacts.createdId(request)).isNull();
    }

    private record Item(String name) {
    }

    private record Paged(List<Item> items, String nextCursor) {
    }

    private record NumberedPage(List<Item> items, Long total) {
    }

    private record EventFeed(List<Item> events) {
    }

    private record Created(java.util.UUID id) {
    }

    private record RunCreated(java.util.UUID runId, String status) {
    }

    private record Versioned(String version) {
    }

    // какие записи список показал: идентификаторы хвоста списка — то, что открыто последним
    @Test
    void shownIdsNameTheTailOfTheList() {
        java.util.List<IdRow> items = new java.util.ArrayList<>();
        for (int i = 1; i <= 250; i++) {
            items.add(new IdRow("id-" + i));
        }

        ActivityResponseFacts.capture(request, new IdPage(items));

        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(250);
        assertThat(ActivityResponseFacts.shownIds(request)).hasSize(100);
        assertThat(ActivityResponseFacts.shownIds(request).get(0)).isEqualTo("id-151");
        assertThat(ActivityResponseFacts.shownIds(request).get(99)).isEqualTo("id-250");
    }

    @Test
    void rowsOfTheJournalItselfAreNamedByTheirSequenceNumbers() {
        ActivityResponseFacts.capture(request, List.of(new SeqRow(7), new SeqRow(9)));

        assertThat(ActivityResponseFacts.shownIds(request)).containsExactly("7", "9");
    }

    @Test
    void listWithoutIdentifiersNamesNothing() {
        ActivityResponseFacts.capture(request, List.of("a", "b"));

        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(2);
        assertThat(ActivityResponseFacts.shownIds(request)).isEmpty();
    }

    // в списке-ответе есть пустой элемент: список сосчитан, показанные идентификаторы не названы — сбоя нет
    @Test
    void listWithANullElementIsCountedAndNamesNoIdentifiers() {
        ActivityResponseFacts.capture(request, java.util.Arrays.asList(new IdRow("id-1"), null, new IdRow("id-3")));

        assertThat(ActivityResponseFacts.recordsNumber(request)).isEqualTo(3);
        assertThat(ActivityResponseFacts.shownIds(request)).isEmpty();
    }

    record SeqRow(long seq) {
    }

    // идентификатор записи называется не только id: у запуска run_id, у записи каталога flow_id, у категории key
    @Test
    void identifierIsReadFromTheFieldTheRecordUses() {
        ActivityResponseFacts.capture(request, List.of(new RunRow("run-1"), new RunRow("run-2")));
        assertThat(ActivityResponseFacts.shownIds(request)).containsExactly("run-1", "run-2");

        MockHttpServletRequest catalogue = new MockHttpServletRequest();
        ActivityResponseFacts.capture(catalogue, List.of(new FlowRow("flow-a"), new FlowRow("flow-b")));
        assertThat(ActivityResponseFacts.shownIds(catalogue)).containsExactly("flow-a", "flow-b");

        MockHttpServletRequest categories = new MockHttpServletRequest();
        ActivityResponseFacts.capture(categories, List.of(java.util.Map.of("key", "auth", "enabled", true)));
        assertThat(ActivityResponseFacts.shownIds(categories)).containsExactly("auth");
    }

    // предпочтение — id: запись с id называет себя им, а не другим идентификатором внутри
    @Test
    void idWinsOverOtherIdentifierFields() {
        ActivityResponseFacts.capture(request, List.of(new GateRow("gate-1", "run-9")));

        assertThat(ActivityResponseFacts.shownIds(request)).containsExactly("gate-1");
    }

    // списки внутри объекта ответа названы по имени: кто из воркеров, какие роли показаны
    @Test
    void namedListsOfAnObjectAreNamedByTheirProperty() {
        ActivityResponseFacts.capture(request, new ServerState(List.of(new WorkerRow("worker_solo"), new WorkerRow("worker_2")),
                List.of(java.util.Map.of("id", "ADMIN"), java.util.Map.of("id", "AUDITOR"))));

        assertThat(ActivityResponseFacts.recordsNumber(request)).isNull();
        assertThat(ActivityResponseFacts.shownIds(request)).isEmpty();
        assertThat(ActivityResponseFacts.shownLists(request)).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of("workers", List.of("worker_solo", "worker_2"), "roles", List.of("ADMIN", "AUDITOR")));
    }

    // список простых строк — идентификаторы только там, где строка сама — идентификатор (логины авторов запусков)
    @Test
    void stringsAreIdentifiersOnlyOnTheRoutesThatNameThem() {
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/runs/creators");
        ActivityResponseFacts.capture(request, List.of("alice", "bob"));
        assertThat(ActivityResponseFacts.shownIds(request)).containsExactly("alice", "bob");

        MockHttpServletRequest tags = new MockHttpServletRequest();
        tags.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/skills/tags");
        ActivityResponseFacts.capture(tags, List.of("git", "release"));
        assertThat(ActivityResponseFacts.shownIds(tags)).isEmpty();
    }

    // поле вида «…Id» — идентификатор, когда записей не называет ни одно из известных полей
    @Test
    void anyFieldNamedLikeAnIdentifierNamesTheRecord() {
        ActivityResponseFacts.capture(request, List.of(new NodeRow("node-exec-1", "run-9")));
        assertThat(ActivityResponseFacts.shownIds(request)).containsExactly("node-exec-1");

        MockHttpServletRequest events = new MockHttpServletRequest();
        ActivityResponseFacts.capture(events, java.util.List.<Object>of(java.util.Map.of("event_id", "e-7", "event_type", "RUN_STARTED")));
        assertThat(ActivityResponseFacts.shownIds(events)).containsExactly("e-7");

        // совсем без идентификатора запись называет себя алиасом или путём
        MockHttpServletRequest states = new MockHttpServletRequest();
        ActivityResponseFacts.capture(states, List.of(new PullRequestRow("api")));
        assertThat(ActivityResponseFacts.shownIds(states)).containsExactly("api");
    }

    private record NodeRow(String nodeExecutionId, String runId) {
    }

    private record PullRequestRow(String alias) {
    }

    private record RunRow(String runId) {
    }

    private record FlowRow(String flowId) {
    }

    private record GateRow(String id, String runId) {
    }

    private record WorkerRow(String workerId) {
    }

    private record ServerState(List<WorkerRow> workers, List<Map<String, String>> roles) {
    }

    private record IdRow(String id) {
    }

    private record IdPage(List<IdRow> items) {
    }
}
