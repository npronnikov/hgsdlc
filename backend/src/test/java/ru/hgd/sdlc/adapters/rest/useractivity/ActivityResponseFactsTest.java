package ru.hgd.sdlc.adapters.rest.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;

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

    private record EventFeed(List<Item> events) {
    }

    private record Created(java.util.UUID id) {
    }

    private record RunCreated(java.util.UUID runId, String status) {
    }

    private record Versioned(String version) {
    }
}
