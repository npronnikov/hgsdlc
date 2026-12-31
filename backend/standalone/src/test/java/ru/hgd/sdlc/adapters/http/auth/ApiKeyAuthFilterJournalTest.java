package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication.Rejection;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Журнал действий о ключах API: успех записи — одно событие на ключ, адрес, агент и маршрут за окно,
 * с настоящим кодом ответа; отказ — событие с причиной и кодом ответа, без предъявленного значения.
 */
class ApiKeyAuthFilterJournalTest {

    private static final String LAUNCH = "/api/external/v1/runs/launch";
    private static final UUID KEY = UUID.randomUUID();
    private static final String OFFICE = "203.0.113.7";
    private static final String ELSEWHERE = "198.51.100.9";

    private final ApiKeyQueryUseCase keys = mock(ApiKeyQueryUseCase.class);
    private final AuthQueryUseCase sessions = mock(AuthQueryUseCase.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final AuthJournal journal = new AuthJournal(recorder,
            new ServletRequestContextAdapter(new AuditUserActivityProperties()), new AuthEventCoalescer(60, recorder::record));
    private final ApiKeyAuthFilter filter = new ApiKeyAuthFilter(keys, journal);

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void unknownKeyIsJournaledAsFailedAuthenticationWithoutThePresentedValue() throws Exception {
        String presented = "hgsk_unknown_canary_value_0123456789abcdef";
        when(keys.checkApiKey(presented)).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        assertThat(run(null, "ApiKey " + presented, 401)).isEqualTo(401);

        UserActivityRecord event = recorded();
        assertThat(event.getType()).isEqualTo(UserActivityType.API_KEY_USED);
        assertThat(event.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("invalid_api_key");
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getEntityType()).isEqualTo("api_key");
        assertThat(event.getEntityId()).isNull();
        assertThat(event.getEntityTitle()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(401);
        assertThat(event.getContext().httpPath()).isEqualTo(LAUNCH);
        assertThat(event.getContext().authMethod()).isEqualTo("api_key");
        assertThat(event.getDetails()).containsEntry("path", LAUNCH).containsEntry("reason", "invalid_api_key");
        assertThat(event.toString()).doesNotContain("hgsk_unknown_canary_value");
    }

    // неизвестный ключ различим по отпечатку: сто попыток одним ключом и сто разных ключей выглядят по-разному
    @Test
    void rejectionCarriesTheFingerprintOfThePresentedValueAndItsFormat() throws Exception {
        String presented = "hgd_" + "0123456789abcdef" + "canary";
        when(keys.checkApiKey(presented)).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        run(null, "ApiKey " + presented, 401);

        UserActivityRecord event = recorded();
        assertThat(event.getDetails()).containsEntry("key_fingerprint", CredentialFingerprint.key(presented));
        assertThat(String.valueOf(event.getDetails().get("key_fingerprint"))).hasSize(12).matches("[0-9a-f]{12}");
        assertThat(event.getDetails()).containsEntry("presented_format", "well_formed");
        assertThat(event.toString()).doesNotContain("canary").doesNotContain("0123456789abcdef");

        when(keys.checkApiKey("short")).thenReturn(ApiKeyAuthentication.rejected(Rejection.MALFORMED));
        run(null, "ApiKey short", 401);
        assertThat(recorded(2).get(1).getDetails()).containsEntry("presented_format", "malformed");
    }

    @Test
    void malformedKeyIsAnInvalidKey() throws Exception {
        when(keys.checkApiKey("short")).thenReturn(ApiKeyAuthentication.rejected(Rejection.MALFORMED));

        run("ApiKey short", 401);

        assertThat(recorded().getErrorCode()).isEqualTo("invalid_api_key");
    }

    @Test
    void revokedAndExpiredKeysReportOnlyTheReason() throws Exception {
        when(keys.checkApiKey("hgsk_revoked"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, key(KEY, Instant.now())));
        when(keys.checkApiKey("hgsk_expired"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, key(UUID.randomUUID(), null)));

        run("ApiKey hgsk_revoked", 401);
        run("ApiKey hgsk_expired", 401);

        List<UserActivityRecord> events = recorded(2);
        UserActivityRecord revoked = events.getFirst();
        assertThat(revoked.getErrorCode()).isEqualTo("api_key_revoked");
        assertThat(revoked.getEntityId()).isNull();
        assertThat(revoked.getEntityTitle()).isNull();
        assertThat(revoked.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(revoked.getContext().sessionId()).isNull();
        assertThat(revoked.getErrorMessage()).isNull();
        assertThat(events.get(1).getErrorCode()).isEqualTo("api_key_expired");
    }

    @Test
    void keyWithMatchingPrefixButWrongSecretIsAMismatch() throws Exception {
        when(keys.checkApiKey("hgsk_forged"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.MISMATCH, key(KEY, null)));

        run("ApiKey hgsk_forged", 401);

        UserActivityRecord event = recorded();
        assertThat(event.getErrorCode()).isEqualTo("api_key_mismatch");
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getEntityId()).isNull();
        assertThat(event.getEntityTitle()).isNull();
        assertThat(event.getContext().sessionId()).isNull();
        assertThat(event.getDetails()).doesNotContainKeys("key_id", "issued_by", "actor_user_id", "key_type");
        // отпечаток предъявленной строки стоит и у известного ключа
        assertThat(event.getDetails()).containsEntry("key_fingerprint", CredentialFingerprint.key("hgsk_forged"));
    }

    @Test
    void answerOfAPublicRouteIsRecordedWithItsOwnStatusAndSaysTheRouteIsPublic() throws Exception {
        when(keys.checkApiKey("hgsk_unknown")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        run("ApiKey hgsk_unknown", 200);

        UserActivityRecord event = recorded();
        assertThat(event.getContext().statusCode()).isEqualTo(200);
        // маршрут открыт без входа: клиент получил свой ответ, а не 401
        assertThat(event.getDetails()).containsEntry("public_route", true);
    }

    @Test
    void protectedRouteCarriesNoPublicRouteMark() throws Exception {
        when(keys.checkApiKey("hgsk_unknown")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        run("ApiKey hgsk_unknown", 401);

        assertThat(recorded().getDetails()).doesNotContainKey("public_route");
    }

    @Test
    void linkedAccountRemainsTheActorEvenWhenTheOperationReturnsForbidden() throws Exception {
        var user = UUID.randomUUID();
        var key = new ApiKeyEntity(KEY, "review-agent", "hgsk_ab12", "hash", Instant.now().plusSeconds(3600),
                Instant.now(), "issuer", Set.of(UUID.randomUUID().toString()),
                new ApiKeyActor(ApiKeyActor.Type.USER, user));
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key, "reviewer"));

        run("ApiKey hgsk_valid", 403);

        var event = recorded();
        assertThat(event.getUserId()).isEqualTo("reviewer");
        assertThat(event.getEntityId()).isEqualTo(KEY.toString());
        assertThat(event.getOnBehalfOf()).isEqualTo("api_key:review-agent");
        assertThat(event.getContext().statusCode()).isEqualTo(403);
        assertThat(event.getDetails()).containsEntry("key_type", "USER")
                .containsEntry("actor_user_id", user.toString()).containsEntry("issued_by", "issuer");
    }

    @Test
    void aRevokedUntypedCredentialIsStillAnAnonymousAttempt() throws Exception {
        var retired = new ApiKeyEntity(KEY, "legacy", "hgsk_ab12", "hash", Instant.now().plusSeconds(90),
                Instant.now(), "issuer", Set.of(), null, Instant.now());
        when(keys.checkApiKey("hgsk_retired")).thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, retired));

        run("ApiKey hgsk_retired", 401);

        var failure = recorded();
        assertThat(failure.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(failure.getOnBehalfOf()).isNull();
        assertThat(failure.getEntityId()).isNull();
        assertThat(failure.getContext().sessionId()).isNull();
        assertThat(failure.getDetails()).doesNotContainKeys("key_id", "issued_by", "key_type", "actor_user_id");
    }

    @Test
    void acceptedKeyIsJournaledAsAuthenticatedWithTheResponseStatus() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));

        assertThat(run("ApiKey hgsk_valid", 201)).isEqualTo(201);

        UserActivityRecord event = recorded();
        assertThat(event.getUserId()).isEqualTo("system");
        assertThat(event.getDetails()).containsEntry("key_id", KEY.toString()).containsEntry("key_type", "SYSTEM")
                .containsEntry("issued_by", "admin").doesNotContainKey("actor_user_id");
        assertThat(event.getOnBehalfOf()).isEqualTo("api_key:ci-launcher");
        assertThat(event.getAction()).isEqualTo("api_key.authenticated");
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        // код ответа — настоящий: событие ушло в журнал после обработки запроса
        assertThat(event.getContext().statusCode()).isEqualTo(201);
        assertThat(event.getCoalesceCount()).isEqualTo(1);
        assertThat(event.getDetails()).containsEntry("path", LAUNCH).containsEntry("requests_in_window", 1)
                .containsEntry("first_request_at", event.getDetails().get("last_request_at"));
    }

    // второй адрес с тем же ключом в ту же минуту — отдельная строка входа
    @Test
    void requestsFromDifferentAddressesAreSeparateEvents() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));

        run(OFFICE, "ApiKey hgsk_valid", 200);
        run(ELSEWHERE, "ApiKey hgsk_valid", 200);

        List<UserActivityRecord> events = recorded(2);
        assertThat(events).extracting(event -> event.getContext().ip()).containsExactly(OFFICE, ELSEWHERE);
        assertThat(events).extracting(UserActivityRecord::getCoalesceCount).containsExactly(1, 1);
    }

    // повтор с того же адреса в окне не пишется, но считается: сумма событий сходится с числом запросов
    @Test
    void repeatsFromTheSameAddressAreCountedAndWrittenWhenTheWindowCloses() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));

        run("ApiKey hgsk_valid", 200);
        run("ApiKey hgsk_valid", 200);
        run("ApiKey hgsk_valid", 200);

        verify(recorder, times(1)).record(any());

        journal.flush();

        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(1).getAction()).isEqualTo("api_key.authenticated");
        assertThat(events.get(1).getCoalesceCount()).isEqualTo(2);
        assertThat(events.get(1).getDetails()).containsEntry("requests_in_window", 2).containsEntry("repeats", true);
        assertThat(events.stream().mapToInt(UserActivityRecord::getCoalesceCount).sum()).isEqualTo(3);
    }

    @Test
    void anotherAgentOrAnotherRouteOpensItsOwnWindow() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));

        MockHttpServletRequest first = new MockHttpServletRequest("GET", LAUNCH);
        first.addHeader("Authorization", "ApiKey hgsk_valid");
        first.addHeader("User-Agent", "ci/1.0");
        filter.doFilter(first, new MockHttpServletResponse(), (req, res) -> ((HttpServletResponse) res).setStatus(200));
        MockHttpServletRequest anotherAgent = new MockHttpServletRequest("GET", LAUNCH);
        anotherAgent.addHeader("Authorization", "ApiKey hgsk_valid");
        anotherAgent.addHeader("User-Agent", "ci/2.0");
        filter.doFilter(anotherAgent, new MockHttpServletResponse(), (req, res) -> ((HttpServletResponse) res).setStatus(200));
        MockHttpServletRequest anotherRoute = new MockHttpServletRequest("POST", LAUNCH);
        anotherRoute.addHeader("Authorization", "ApiKey hgsk_valid");
        anotherRoute.addHeader("User-Agent", "ci/1.0");
        filter.doFilter(anotherRoute, new MockHttpServletResponse(), (req, res) -> ((HttpServletResponse) res).setStatus(200));

        assertThat(recorded(3)).extracting(event -> event.getContext().httpMethod()).containsExactly("GET", "GET", "POST");
    }

    // идентификатор в пути не делает каждый запрос отдельным окном: форма маршрута одна
    @Test
    void identifiersInThePathDoNotSplitTheWindow() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));
        String base = "/api/external/v1/runs/";

        run(null, base + "11111111-1111-1111-1111-111111111111/cancel", "ApiKey hgsk_valid", 200);
        run(null, base + "22222222-2222-2222-2222-222222222222/cancel", "ApiKey hgsk_valid", 200);

        verify(recorder, times(1)).record(any());
    }

    // отказ сливаются по ключу и адресу: второй адрес с отозванным ключом виден отдельно
    @Test
    void rejectionsFromDifferentAddressesAreSeparateEvents() throws Exception {
        when(keys.checkApiKey("hgsk_revoked"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, key(KEY, Instant.now())));

        run(OFFICE, "ApiKey hgsk_revoked", 401);
        run(ELSEWHERE, "ApiKey hgsk_revoked", 401);

        assertThat(recorded(2)).extracting(event -> event.getContext().ip()).containsExactly(OFFICE, ELSEWHERE);
    }

    @Test
    void repeatsOfTheSameRejectionAreMergedWithinTheWindow() throws Exception {
        when(keys.checkApiKey("hgsk_first")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));
        when(keys.checkApiKey("hgsk_second")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        run("ApiKey hgsk_first", 401);
        run("ApiKey hgsk_first", 401);
        run("ApiKey hgsk_second", 401);
        run("ApiKey hgsk_first", 401);

        verify(recorder, times(2)).record(any());
    }

    // ключ в чужой схеме фильтр не проверяет и сессией он не является — но журнал видит неудачную аутентификацию ключом
    @Test
    void apiKeyInTheBearerSchemeIsJournaledAsAWrongSchemeRejection() throws Exception {
        String presented = "hgd_" + "0123456789abcdef" + "secret";

        assertThat(run(null, "Bearer " + presented, 401)).isEqualTo(401);

        UserActivityRecord event = recorded();
        assertThat(event.getType()).isEqualTo(UserActivityType.API_KEY_USED);
        assertThat(event.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getErrorCode()).isEqualTo("invalid_api_key");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(401);
        assertThat(event.getDetails()).containsEntry("reason", "wrong_scheme")
                .containsEntry("key_fingerprint", CredentialFingerprint.key(presented))
                .containsEntry("presented_format", "well_formed");
        assertThat(event.toString()).doesNotContain("0123456789abcdef").doesNotContain("abcdefsecret");
        // сам фильтр ключ не проверял: решение о запросе приняли остальные фильтры цепочки
        verify(keys, never()).checkApiKey(any());
    }

    @Test
    void shortBearerWithTheKeyPrefixIsAJournaledAsAMalformedWrongScheme() throws Exception {
        run(null, "Bearer hgd_x1", 401);

        assertThat(recorded().getDetails()).containsEntry("reason", "wrong_scheme").containsEntry("presented_format", "malformed");
    }

    // ключ в схеме Bearer — одна строка при любом порядке фильтров аутентификации: с входом по токену
    // провайдера фильтр ключей идёт первым, без него — вторым. Оба узнают значение ключа по форме:
    // фильтр сессий проверяет его как токен (решение о запросе прежнее), но не пишет о нём вторую строку
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void apiKeyInTheBearerSchemeIsOneRowWhateverTheFilterOrder(boolean sessionFilterFirst) throws Exception {
        String presented = "hgd_" + "0123456789abcdef" + "secret";
        UserActivityRecorder shared = mock(UserActivityRecorder.class);
        AuthJournal journal = new AuthJournal(shared,
                new ServletRequestContextAdapter(new AuditUserActivityProperties()), null);
        Filter first = sessionFilterFirst ? new TokenAuthFilter(sessions, journal)
                : new ApiKeyAuthFilter(keys, journal);
        Filter second = sessionFilterFirst ? new ApiKeyAuthFilter(keys, journal)
                : new TokenAuthFilter(sessions, journal);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", LAUNCH);
        request.addHeader("Authorization", "Bearer " + presented);
        MockHttpServletResponse response = new MockHttpServletResponse();

        first.doFilter(request, response, (req, res) -> second.doFilter(req, res,
                (inner, innerRes) -> ((HttpServletResponse) innerRes).setStatus(401)));

        assertThat(response.getStatus()).isEqualTo(401);
        verify(sessions).authenticateSession(presented);
        verify(keys, never()).checkApiKey(any());
        // ровно одно событие — фильтра ключей; фильтр сессий о том же значении строки не оставил
        List<UserActivityRecord> events = recorded(shared, 1);
        UserActivityRecord event = events.getFirst();
        assertThat(event.getType()).isEqualTo(UserActivityType.API_KEY_USED);
        assertThat(event.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(event.getDetails()).containsEntry("reason", "wrong_scheme");
    }

    // строка сессии — не ключ: за неё отвечает фильтр сессий, и события о ней здесь нет
    @Test
    void sessionTokenInTheBearerSchemeIsNotJournaledByTheKeyFilter() throws Exception {
        run(null, "Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf", 401);

        verify(recorder, never()).record(any());
    }

    @Test
    void requestsWithoutAnApiKeyAreNotJournaled() throws Exception {
        run(null, 401);
        run("Bearer expired-session-token", 401);

        verify(recorder, never()).record(any());
    }

    @Test
    void journalFailureDoesNotBreakTheRequest() throws Exception {
        when(keys.checkApiKey("hgsk_unknown")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));
        doThrow(new IllegalStateException("journal is down")).when(recorder).record(any());

        assertThat(run("ApiKey hgsk_unknown", 401)).isEqualTo(401);
    }

    private int run(String authorization, int answerStatus) throws Exception {
        return run(null, authorization, answerStatus);
    }

    private int run(String remoteAddress, String authorization, int answerStatus) throws Exception {
        return run(remoteAddress, LAUNCH, authorization, answerStatus);
    }

    private int run(String remoteAddress, String path, String authorization, int answerStatus) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        if (remoteAddress != null) {
            request.setRemoteAddr(remoteAddress);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(answerStatus));
        return response.getStatus();
    }

    private UserActivityRecord recorded() {
        return recorded(1).getFirst();
    }

    private List<UserActivityRecord> recorded(int count) {
        return recorded(recorder, count);
    }

    private static List<UserActivityRecord> recorded(UserActivityRecorder into, int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(into, times(count)).record(captor.capture());
        return captor.getAllValues();
    }

    private static ApiKeyEntity key(UUID id, Instant revokedAt) {
        ApiKeyEntity key = new ApiKeyEntity(id, "ci-launcher", "hgsk_ab12", "hash",
                Instant.now().plusSeconds(3600), Instant.now(), "admin", Set.of(java.util.UUID.randomUUID().toString()),
                ApiKeyActor.system());
        if (revokedAt != null) {
            key.revoke(revokedAt);
        }
        return key;
    }
}
