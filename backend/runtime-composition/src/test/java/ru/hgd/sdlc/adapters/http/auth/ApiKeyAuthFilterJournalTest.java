package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication.Rejection;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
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
 * Журнал действий о ключах API: успех записи — одно событие на ключ за окно; отказ — событие с причиной
 * и кодом ответа, без предъявленного значения.
 */
class ApiKeyAuthFilterJournalTest {

    private static final String LAUNCH = "/api/external/v1/runs/launch";
    private static final UUID KEY = UUID.randomUUID();

    private final ApiKeyQueryUseCase keys = mock(ApiKeyQueryUseCase.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ApiKeyAuthFilter filter = new ApiKeyAuthFilter(keys, recorder, 60,
            new ServletRequestContextAdapter(new AuditUserActivityProperties()));

    @Test
    void unknownKeyIsJournaledAsFailedAuthenticationWithoutThePresentedValue() throws Exception {
        String presented = "hgsk_unknown_canary_value_0123456789abcdef";
        when(keys.checkApiKey(presented)).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        assertThat(run("ApiKey " + presented, 401)).isEqualTo(401);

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

    @Test
    void malformedKeyIsAnInvalidKey() throws Exception {
        when(keys.checkApiKey("short")).thenReturn(ApiKeyAuthentication.rejected(Rejection.MALFORMED));

        run("ApiKey short", 401);

        assertThat(recorded().getErrorCode()).isEqualTo("invalid_api_key");
    }

    @Test
    void revokedAndExpiredKeysAreNamedInTheirRejections() throws Exception {
        when(keys.checkApiKey("hgsk_revoked"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, key(KEY, Instant.now())));
        when(keys.checkApiKey("hgsk_expired"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.INACTIVE, key(UUID.randomUUID(), null)));

        run("ApiKey hgsk_revoked", 401);
        run("ApiKey hgsk_expired", 401);

        List<UserActivityRecord> events = recorded(2);
        UserActivityRecord revoked = events.getFirst();
        assertThat(revoked.getErrorCode()).isEqualTo("api_key_revoked");
        assertThat(revoked.getEntityId()).isEqualTo(KEY.toString());
        assertThat(revoked.getEntityTitle()).isEqualTo("ci-launcher");
        assertThat(revoked.getUserId()).isEqualTo("admin");
        assertThat(revoked.getErrorMessage()).doesNotContain("hgsk_");
        assertThat(events.get(1).getErrorCode()).isEqualTo("api_key_expired");
    }

    @Test
    void keyWithMatchingPrefixButWrongSecretIsAMismatch() throws Exception {
        when(keys.checkApiKey("hgsk_forged"))
                .thenReturn(ApiKeyAuthentication.rejected(Rejection.MISMATCH, key(KEY, null)));

        run("ApiKey hgsk_forged", 401);

        UserActivityRecord event = recorded();
        assertThat(event.getErrorCode()).isEqualTo("api_key_mismatch");
        assertThat(event.getEntityTitle()).isEqualTo("ci-launcher");
    }

    @Test
    void answerOfAPublicRouteIsRecordedWithItsOwnStatus() throws Exception {
        when(keys.checkApiKey("hgsk_unknown")).thenReturn(ApiKeyAuthentication.rejected(Rejection.UNKNOWN));

        run("ApiKey hgsk_unknown", 200);

        assertThat(recorded().getContext().statusCode()).isEqualTo(200);
    }

    @Test
    void acceptedKeyIsJournaledAsAuthenticatedAndNeverAsRejected() throws Exception {
        when(keys.checkApiKey("hgsk_valid")).thenReturn(ApiKeyAuthentication.authenticated(key(KEY, null)));

        run("ApiKey hgsk_valid", 201);

        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo("api_key.authenticated");
        assertThat(captor.getValue().getResult()).isEqualTo(ActivityResult.SUCCESS);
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
        MockHttpServletRequest request = new MockHttpServletRequest("POST", LAUNCH);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(answerStatus));
        return response.getStatus();
    }

    private UserActivityRecord recorded() {
        return recorded(1).getFirst();
    }

    private List<UserActivityRecord> recorded(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(captor.capture());
        return captor.getAllValues();
    }

    private static ApiKeyEntity key(UUID id, Instant revokedAt) {
        ApiKeyEntity key = new ApiKeyEntity(id, "ci-launcher", "hgsk_ab12", "hash",
                Instant.now().plusSeconds(3600), Instant.now(), "admin", Set.of());
        if (revokedAt != null) {
            key.revoke(revokedAt);
        }
        return key;
    }
}
