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
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Optional;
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
@ActiveProfiles({"test", "test-v2"})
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
        given(apiKeyQueryUseCase.authenticateApiKey(anyString())).willReturn(Optional.of(apiKey()));
        mockMvc.perform(get("/api/external/v1/echo").header("Authorization", "ApiKey hgd_test"))
                .andExpect(status().isOk())
                .andExpect(content().string("echo"));
    }

    @Test
    void invalidApiKeyStillRejectedWhenOidcEnabled() throws Exception {
        given(apiKeyQueryUseCase.authenticateApiKey(anyString())).willReturn(Optional.empty());
        mockMvc.perform(get("/api/external/v1/echo").header("Authorization", "ApiKey hgd_bad"))
                .andExpect(status().isUnauthorized());
    }

    // Opaque-сессия (UUID без точек) маршрутизируется мимо JwtAuthFilter
    // и должна аутентифицироваться, как и без OIDC.
    @Test
    void opaqueBearerSessionPassesWhenOidcEnabled() throws Exception {
        given(authQueryUseCase.authenticate(anyString())).willReturn(sessionUser());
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
        given(authQueryUseCase.authenticate(anyString())).willReturn(disabled);
        mockMvc.perform(get("/api/protected").header("Authorization", "Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf"))
                .andExpect(status().isUnauthorized());
    }

    private static ApiKeyEntity apiKey() {
        return new ApiKeyEntity(UUID.randomUUID(), "test-key", "hgd_test", "hash",
                Instant.now().plusSeconds(3600), Instant.now(), "admin", Set.of());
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

            @GetMapping("/api/external/v1/echo")
            String externalEcho() {
                return "echo";
            }
        }
    }
}
