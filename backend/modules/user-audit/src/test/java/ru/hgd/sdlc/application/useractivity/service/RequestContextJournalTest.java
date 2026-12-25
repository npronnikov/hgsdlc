package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class RequestContextJournalTest {

    private static final String JWT = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ2aWN0aW0ifQ.SIGNATURECANARY";
    private static final String PADDED_PATH = "/api/projects/00000000-0000-0000-0000-000000000000/webhooks/outbound/"
            + "00000000-00000000-0000-000000000000/x";

    private final ServletRequestContextAdapter adapter = new ServletRequestContextAdapter(new AuditUserActivityProperties());
    private final ActivityDetailsSanitizer sanitizer = new DefaultActivityDetailsSanitizer(new ObjectMapper());

    @Test
    void agentAndPathAreMaskedBeforeTheyAreCut() {
        // секрет начинается до границы колонки (512) и заканчивается после неё
        String path = PADDED_PATH + "a".repeat(480 - PADDED_PATH.length()) + JWT;
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.addHeader("User-Agent", "Mozilla/5.0 " + "y".repeat(470) + " " + JWT);

        ActivityRequestContext context = adapter.of(request, 200);
        UserActivityEventEntity event = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.USER_VIEW).action("runs.get").userId("bob").context(context).build(),
                context, sanitizer, Instant.EPOCH, "node-1");

        // усечение на 512-м знаке раньше маскировки оставляло начало JWT, которое уже не узнать по форме
        assertThat(event.getUserAgent()).hasSizeLessThanOrEqualTo(512).contains("[REDACTED:jwt]")
                .doesNotContain("eyJhbGciOiJIUzI1");
        assertThat(event.getHttpPath()).hasSizeLessThanOrEqualTo(512).contains("[REDACTED:jwt]")
                .doesNotContain("eyJhbGciOiJIUzI1");
    }

    // идентификатор прокси читается только от доверенного прокси и не подменяет идентификатор самого запроса
    @Test
    void upstreamRequestIdOfATrustedProxyIsKeptApartFromTheRequestId() {
        MockHttpServletRequest fromProxy = new MockHttpServletRequest("GET", "/api/projects");
        fromProxy.setRemoteAddr("127.0.0.1");
        fromProxy.addHeader("X-Request-Id", "edge-7f3a");
        ServletRequestContextAdapter behindProxy = new ServletRequestContextAdapter(propertiesWithProxies("127.0.0.1"));
        ActivityRequestContext context = behindProxy.of(fromProxy, 200);

        assertThat(context.upstreamRequestId()).isEqualTo("edge-7f3a");
        assertThat(context.requestId()).isNotEqualTo("edge-7f3a").hasSize(36);

        // от адреса вне списка заголовок игнорируется, даже если прокси настроен
        MockHttpServletRequest direct = new MockHttpServletRequest("GET", "/api/projects");
        direct.setRemoteAddr("203.0.113.9");
        direct.addHeader("X-Request-Id", "edge-7f3a");
        assertThat(behindProxy.of(direct, 200).upstreamRequestId()).isNull();
        assertThat(adapter.of(fromProxy, 200).upstreamRequestId()).isNull();
    }

    @Test
    void upstreamRequestIdSurvivesOnlyAsADetail() {
        MockHttpServletRequest fromProxy = new MockHttpServletRequest("GET", "/api/projects");
        fromProxy.setRemoteAddr("127.0.0.1");
        fromProxy.addHeader("X-Request-Id", "edge-7f3a");
        ActivityRequestContext context = new ServletRequestContextAdapter(propertiesWithProxies("127.0.0.1")).of(fromProxy, 200);

        UserActivityEventEntity event = UserActivityEventFactory.create(UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION).action("projects.update").userId("bob").context(context).build(),
                context, sanitizer, Instant.EPOCH, "node-1");

        assertThat(event.getRequestId()).isEqualTo(context.requestId()).isNotEqualTo("edge-7f3a");
        assertThat(event.getDetailsJson()).isEqualTo("{\"upstream_request_id\":\"edge-7f3a\"}");
    }

    private static AuditUserActivityProperties propertiesWithProxies(String... proxies) {
        AuditUserActivityProperties properties = new AuditUserActivityProperties();
        properties.setTrustedProxies(java.util.List.of(proxies));
        return properties;
    }

    @Test
    void ordinaryAgentAndPathAreKept() {
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/projects/11111111-1111-1111-1111-111111111111");
        request.addHeader("User-Agent", "  Mozilla/5.0 (X11)  ");
        request.setMethod("PATCH");

        ActivityRequestContext context = adapter.of(request, 200);

        assertThat(context.userAgent()).isEqualTo("Mozilla/5.0 (X11)");
        assertThat(context.httpPath()).isEqualTo("/api/projects/11111111-1111-1111-1111-111111111111");
        assertThat(context.httpMethod()).isEqualTo("PATCH");
        assertThat(adapter.of(new MockHttpServletRequest("GET", "/api/runs"), 200).userAgent()).isNull();
    }
}
