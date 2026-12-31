package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.http.auth.AuthenticationEvents;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Цепочка security-фильтров при включённом OIDC (задан auth.oidc.jwk-set-uri):
 * порядок ApiKey → JWT → opaque. JWKS-эндпоинт фиктивный — decode вызывается
 * только для JWT-shaped Bearer, а сценарии ниже его не шлют, поэтому сетевых
 * обращений к нему нет.
 */
@SpringBootTest(classes = OidcEnabledSecurityTest.TestApplication.class,
        properties = "auth.oidc.jwk-set-uri=http://localhost:9/jwks")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class OidcEnabledSecurityTest {
    @MockBean
    private AuthQueryUseCase authQueryUseCase;

    @MockBean
    private ApiKeyQueryUseCase apiKeyQueryUseCase;

    @MockBean
    private ru.hgd.sdlc.application.authz.AuthorizationService authorizationService;

    @MockBean
    private OidcUserResolver oidcUserResolver;

    @MockBean
    private org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

    /** Слушатель общего порта цепочки (его реализует журнал действий): в этой урезанной сборке его место — мок. */
    @MockBean
    private AuthenticationEvents events;

    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzZXNzaW9uLXVzZXIifQ.c2lnbmF0dXJl";

    private final MockMvc mockMvc;

    @Autowired
    OidcEnabledSecurityTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    // Регрессия: TokenAuthFilter при включённом OIDC выполняется после
    // ApiKeyAuthFilter и раньше начинался с clearContext() — затирал уже
    // установленную ApiKey-аутентификацию, и /api/external/v1/** отвечал 401
    // всем CLI/external-адаптерам.
    @Test
    void apiKeyRequestPassesWhenOidcEnabled() throws Exception {
        given(apiKeyQueryUseCase.checkApiKey(anyString())).willReturn(ApiKeyAuthentication.authenticated(apiKey()));
        mockMvc.perform(get("/api/external/v1/runs/00000000-0000-0000-0000-000000000001").header("Authorization", "ApiKey hgd_test"))
                .andExpect(status().isOk())
                .andExpect(content().string("echo"));
    }

    @Test
    void invalidApiKeyStillRejectedWhenOidcEnabled() throws Exception {
        given(apiKeyQueryUseCase.checkApiKey(anyString()))
                .willReturn(ApiKeyAuthentication.rejected(ApiKeyAuthentication.Rejection.UNKNOWN));
        mockMvc.perform(get("/api/external/v1/runs/00000000-0000-0000-0000-000000000001").header("Authorization", "ApiKey hgd_bad"))
                .andExpect(status().isUnauthorized());
    }

    // Opaque-сессия (UUID без точек) маршрутизируется мимо JwtAuthFilter
    // и должна аутентифицироваться, как и без OIDC.
    @Test
    void opaqueBearerSessionPassesWhenOidcEnabled() throws Exception {
        given(authQueryUseCase.authenticateSession(anyString()))
                .willReturn(new AuthQueryUseCase.AuthenticatedSession(sessionUser(), null));
        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf"))
                .andExpect(status().isOk())
                .andExpect(content().string("protected"));
    }

    @Test
    void disabledOpaqueSessionUserStillRejectedWhenOidcEnabled() throws Exception {
        User disabled = User.builder()
                .id(UUID.randomUUID())
                .username("disabled")
                .displayName("Disabled")
                .passwordHash("hash")
                .enabled(false)
                .createdAt(Instant.now())
                .build();
        given(authQueryUseCase.authenticateSession(anyString()))
                .willReturn(new AuthQueryUseCase.AuthenticatedSession(disabled, null));
        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf"))
                .andExpect(status().isUnauthorized());
    }

    // Каждый запрос с валидным JWT фильтр сообщает слушателю порта (его реализует журнал действий)
    // и спрашивает, первый ли это запрос с токеном; вход сообщает только первым из них — после обработки
    // запроса, с настоящим кодом ответа (см. OidcLoginJournalTest).
    @Test
    void firstRequestWithAJwtIsJournaledAsALoginOncePerToken() throws Exception {
        org.springframework.security.oauth2.jwt.Jwt jwt = new org.springframework.security.oauth2.jwt.Jwt(
                TOKEN, Instant.now().minusSeconds(60), Instant.now().plusSeconds(600),
                Map.of("alg", "RS256"), Map.of("sub", "session-user"));
        given(jwtDecoder.decode(TOKEN)).willReturn(jwt);
        User user = sessionUser();
        given(oidcUserResolver.resolve(jwt)).willReturn(user);
        given(events.firstRequest(jwt)).willReturn(true, false);

        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isOk());

        // фильтр спрашивает о каждом аутентифицированном запросе; вход сообщён один раз
        org.mockito.Mockito.verify(events, org.mockito.Mockito.times(2)).firstRequest(jwt);
        // источник роли (клеймы токена или база) журнал узнаёт у распознавателя сам — фильтр его не передаёт
        org.mockito.Mockito.verify(events).loggedIn(
                org.mockito.ArgumentMatchers.eq(user), org.mockito.ArgumentMatchers.eq(jwt),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
        // способ входа цепочка тоже сообщает: по одному разу на запрос
        org.mockito.Mockito.verify(events, org.mockito.Mockito.times(2))
                .recognized(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(AuthenticationEvents.OIDC),
                        org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void rejectedJwtIsNotJournaledAsALogin() throws Exception {
        given(jwtDecoder.decode(TOKEN)).willThrow(new org.springframework.security.oauth2.jwt.JwtException("expired"));

        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer " + TOKEN))
                .andExpect(status().isUnauthorized());

        // одна попытка — одно сообщение об отклонённом токене; входом оно не становится
        org.mockito.Mockito.verify(events).providerTokenRejected(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(401),
                org.mockito.ArgumentMatchers.eq(TOKEN), org.mockito.ArgumentMatchers.any(RuntimeException.class));
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never()).firstRequest(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verify(events, org.mockito.Mockito.never())
                .loggedIn(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
    }

    private static ApiKeyEntity apiKey() {
        return new ApiKeyEntity(UUID.randomUUID(), "test-key", "hgd_test", "hash",
                Instant.now().plusSeconds(3600), Instant.now(), "admin", Set.of(java.util.UUID.randomUUID().toString()),
                ru.hgd.sdlc.domain.auth.ApiKeyActor.system());
    }

    private static User sessionUser() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("session-user")
                .displayName("Session User")
                .passwordHash("hash")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, OidcAuthConfig.class, WebMvcConfig.class, IdempotencyInterceptor.class,
            StrayAsyncDispatchInterceptor.class, WorkerWriterFenceHealthIndicator.class})
    static class TestApplication {
        @RestController
        static class ProtectedApiController {
            @GetMapping("/api/protected")
            String protectedEndpoint() {
                return "protected";
            }

            @GetMapping("/api/external/v1/runs/00000000-0000-0000-0000-000000000001")
            String externalEcho() {
                return "echo";
            }
        }
    }
}
