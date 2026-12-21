package ru.hgd.sdlc.adapters.http.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Адрес вебхука в журнале — место назначения: путь, запрос и поддомены не попадают в него. */
class ActivityEntityProjectionWebhookTest {

    private static final UUID HOOK = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final String TOKEN = "CANARY-hook-token";
    /** Ссылка на токен в хранилище секретов: в журнал не попадает ни она, ни сам токен. */
    private static final String SECRET_REF = "encdb://CANARY-hook-secret";

    private final WebhookRepository webhooks = mock(WebhookRepository.class);
    private final ActivityEntityProjection projection = new ActivityEntityProjection(
            null, null, null, webhooks, null, null, null, null, null, null, null, null, null, new ObjectMapper(), Optional.empty());

    @Test
    void hostIsTheRegistrableDomainWithoutTokenBearingSubdomains() {
        when(webhooks.findOutboundHookById(HOOK)).thenReturn(Optional.of(hook("https://tokencanary.webhook.example/")));

        Map<String, Object> state = projection.read("outbound_webhook", HOOK, null).orElseThrow();

        assertThat(state).containsEntry("scheme", "https").containsEntry("host", "webhook.example")
                .containsEntry("path_chars", 1).containsEntry("has_query", false);
        assertThat(state.toString()).doesNotContain("tokencanary").doesNotContain(TOKEN).doesNotContain(SECRET_REF);
        // смена адреса при тех же схеме, домене и длине пути видна фактом
        assertThat(state).containsKey(ActivityEntityProjection.COMPARE_PREFIX + "url_changed")
                .containsKey(ActivityEntityProjection.COMPARE_PREFIX + "key_replaced");
    }

    @Test
    void hostKeepsWhatIdentifiesTheOrganization() {
        when(webhooks.findOutboundHookById(HOOK)).thenReturn(Optional.of(hook("https://hooks.example.com/T0123/B012/"
                + TOKEN + "?token=QCANARY&x=1")));

        Map<String, Object> state = projection.read("outbound_webhook", HOOK, null).orElseThrow();

        assertThat(state.get("host")).isEqualTo("example.com");
        assertThat(state.get("path_chars")).isEqualTo(("/T0123/B012/" + TOKEN).length());
        assertThat(state.get("has_query")).isEqualTo(true);
        assertThat(state.toString()).doesNotContain("T0123").doesNotContain(TOKEN).doesNotContain("QCANARY")
                .doesNotContain(SECRET_REF);
    }

    @Test
    void addressesWithoutADomainToRegisterAreKept() {
        assertThat(host("https://user:PWSCANARY@host.example/x")).isEqualTo("host.example");
        assertThat(host("https://host.example:8443/x")).isEqualTo("host.example");
        assertThat(host("HTTP://HOST.EXAMPLE/X")).isEqualTo("host.example");
        assertThat(host("//host.example/path")).isEqualTo("host.example");
        assertThat(host("https://[::1]:443/x?q=1")).isEqualTo("[::1]");
        assertThat(host("https://192.0.2.10:8443/x")).isEqualTo("192.0.2.10");
        assertThat(host("http://localhost:8080/x")).isEqualTo("localhost");
        // имя с подчёркиванием не разбирается как хост: остаётся Authority без учётных данных и поддомена
        assertThat(host("https://tokencanary.api_scm.example.com/x")).isEqualTo("example.com");
        // известный суффикс из двух меток: домен регистрируется на третьем уровне
        assertThat(host("https://tokencanary.team.hooks.co.uk/x")).isEqualTo("hooks.co.uk");
        // адреса без хоста нет
        assertThat(host("host.example/path")).isNull();
        assertThat(host("mailto:a@b")).isNull();
    }

    private String host(String url) {
        when(webhooks.findOutboundHookById(HOOK)).thenReturn(Optional.of(hook(url)));
        return (String) projection.read("outbound_webhook", HOOK, null).orElseThrow().get("host");
    }

    private static OutboundHookEntity hook(String url) {
        return OutboundHookEntity.builder().id(HOOK).projectId(UUID.randomUUID()).name("release").displayName("Release")
                .url(url).method("POST").event(WebhookEvent.RUN_COMPLETED).headerName("X-Token").secretRef(SECRET_REF)
                .createdAt(Instant.EPOCH).build();
    }
}
