package ru.hgd.sdlc.adapters.http.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Подробности действия, которые служба оставила журналу через порт: лежат в запросе под одним
 * атрибутом с теми, что оставил контроллер; позднейшие заменяют одноимённые, пустые не добавляются.
 */
class ServletRequestContextAdapterRequestDetailsTest {

    private final ServletRequestContextAdapter adapter = new ServletRequestContextAdapter(new AuditUserActivityProperties());
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/runs/purge");

    @AfterEach
    void releaseRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void detailsOfTheServiceAreKeptInTheRequestUnderTheSharedAttribute() {
        bind();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("delete_before", "2026-02-01T00:00:00Z");
        facts.put("dry_run", true);
        facts.put("run_ids", List.of("first", "second"));

        adapter.addDetails(facts);

        assertThat(request.getAttribute(ServletRequestContextAdapter.REQUEST_DETAILS_ATTRIBUTE)).isEqualTo(facts);
        assertThat(ServletRequestContextAdapter.requestDetails(request))
                .containsEntry("delete_before", "2026-02-01T00:00:00Z")
                .containsEntry("dry_run", true)
                .containsEntry("run_ids", List.of("first", "second"));
    }

    @Test
    void laterDetailsReplaceSameNamedKeysAndKeepTheRest() {
        bind();
        // контроллер оставил своё, служба добавила своё: читается вместе, одноимённый ключ — последний
        ServletRequestContextAdapter.addRequestDetails(request, Map.of("dry_run", false, "candidate_run_count", 7));

        adapter.addDetails(Map.of("dry_run", true, "run_ids", List.of("run")));

        assertThat(ServletRequestContextAdapter.requestDetails(request)).containsOnly(
                Map.entry("dry_run", true), Map.entry("candidate_run_count", 7), Map.entry("run_ids", List.of("run")));
    }

    @Test
    void emptyAndNullDetailsAddNothingAndNullKeysAndValuesAreNotRead() {
        bind();

        adapter.addDetails(Map.of());
        adapter.addDetails(null);

        assertThat(request.getAttribute(ServletRequestContextAdapter.REQUEST_DETAILS_ATTRIBUTE)).isNull();
        assertThat(ServletRequestContextAdapter.requestDetails(request)).isEmpty();

        Map<String, Object> withGaps = new LinkedHashMap<>();
        withGaps.put("resumed_count", 2);
        withGaps.put(null, "no key");
        withGaps.put("absent", null);
        adapter.addDetails(withGaps);

        // копия без пустых имён и значений: журнал не получит ключа «null»
        assertThat(ServletRequestContextAdapter.requestDetails(request)).containsExactly(Map.entry("resumed_count", 2));
    }

    @Test
    void detailsAreACopyNotTheStoredMap() {
        bind();
        adapter.addDetails(Map.of("resumed_count", 1));

        Map<String, Object> read = ServletRequestContextAdapter.requestDetails(request);
        read.put("resumed_count", 99);

        assertThat(ServletRequestContextAdapter.requestDetails(request)).containsEntry("resumed_count", 1);
    }

    @Test
    void outsideARequestDetailsChangeNothing() {
        RequestContextHolder.resetRequestAttributes();

        assertThatCode(() -> adapter.addDetails(Map.of("resumed_count", 1))).doesNotThrowAnyException();
        assertThat(ServletRequestContextAdapter.requestDetails(request)).isEmpty();
    }

    private void bind() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
}
