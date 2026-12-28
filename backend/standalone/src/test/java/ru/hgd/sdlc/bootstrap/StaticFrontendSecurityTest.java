package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.StrayAsyncDispatchInterceptor;
import ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;

@SpringBootTest(classes = StaticFrontendSecurityTest.TestApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class StaticFrontendSecurityTest {
    @MockBean
    private AuthQueryUseCase authQueryUseCase;

    @MockBean
    private ApiKeyQueryUseCase apiKeyQueryUseCase;

    @MockBean
    private ru.hgd.sdlc.application.authz.AuthorizationService authorizationService;

    private final MockMvc mockMvc;

    @Autowired
    StaticFrontendSecurityTest(MockMvc mockMvc) {
        this.mockMvc = mockMvc;
    }

    @Test
    void kubernetesHealthProbesArePublicAndHideHealthDetails() throws Exception {
        for (String probe : java.util.List.of("liveness", "readiness")) {
            mockMvc.perform(get("/actuator/health/" + probe))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"))
                    .andExpect(jsonPath("$.components").doesNotExist());
        }
        mockMvc.perform(get("/actuator/health/unlisted"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void h2ConsoleIsDeniedEvenToAnAuthenticatedUser() throws Exception {
        given(authQueryUseCase.authenticateSession(anyString()))
                .willReturn(new AuthQueryUseCase.AuthenticatedSession(bearerUserWithoutRoles(), null));
        mockMvc.perform(get("/h2-console/login.do").header("Authorization", "Bearer token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void staticFrontendEntryPointIsPublic() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
    }

    @Test
    void staticFrontendIndexIsPublic() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<div id=\"root\"></div>")));
    }

    @Test
    void staticFrontendAssetsArePublic() throws Exception {
        mockMvc.perform(get("/assets/app.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("window.__hgsdlcStaticSmoke = true;")));
    }

    @Test
    void staticFrontendSvgFaviconIsPublic() throws Exception {
        mockMvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<svg")));
    }

    @Test
    void apiRoutesStillRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/protected"))
                .andExpect(status().isUnauthorized());
    }

    // Security-слой отвечает общим API-конвертом: фронт разбирает {status:'error', error:{code}}
    // и по коду решает, что делать (401 → redirect на логин).
    @Test
    void unauthenticatedRequestGetsErrorEnvelope() throws Exception {
        mockMvc.perform(get("/api/protected"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
    }

    // Аутентифицированный пользователь без нужной роли должен получать 403 (а не 401
    // от вложенного sendError на ERROR-dispatch) — тоже в конверте.
    @Test
    void wrongRoleRequestGetsForbiddenEnvelope() throws Exception {
        given(authQueryUseCase.authenticateSession(anyString()))
                .willReturn(new AuthQueryUseCase.AuthenticatedSession(bearerUserWithoutRoles(), null));
        mockMvc.perform(get("/api/external/v1/echo").header("Authorization", "Bearer token"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value("error"))
                .andExpect(jsonPath("$.error.code").value("forbidden"));
    }

    // ERROR-dispatch (рендер /error после sendError, в т.ч. при обрыве async/SSE) не должен
    // отбиваться security-цепочкой с пустым контекстом — иначе AccessDeniedException
    // вылетает в Tomcat с ERROR-логом на ~200 строк.
    @Test
    void errorPageIsNotDeniedBySecurity() throws Exception {
        mockMvc.perform(get("/error"))
                .andExpect((ResultMatcher) result -> {
                    int status = result.getResponse().getStatus();
                    if (status == 401 || status == 403) {
                        throw new AssertionError(
                                "/error must not be denied by security filter chain, got " + status);
                    }
                });
    }

    // «Осиротевшая» ASYNC-диспетчеризация (без concurrent result — гонка обрыва SSE-клиента)
    // проходит security (permitAll для ASYNC), но НЕ должна повторно вызывать контроллер:
    // при мёртвой сессии это NPE по null-Authentication, при живой — дубль SSE-подписки.
    @Test
    void strayAsyncDispatchDoesNotReInvokeHandler() throws Exception {
        mockMvc.perform(get("/api/protected")
                        .with(req -> {
                            req.setDispatcherType(DispatcherType.ASYNC);
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(request().attribute("protectedHit", nullValue()));
    }

    private static User bearerUserWithoutRoles() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("no-roles")
                .displayName("No Roles")
                .passwordHash("hash")
                .enabled(true)
                .createdAt(java.time.Instant.now())
                .build();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, WebMvcConfig.class, IdempotencyInterceptor.class,
            StrayAsyncDispatchInterceptor.class, StaticFrontendController.class, WorkerWriterFenceHealthIndicator.class})
    static class TestApplication {
        @RestController
        static class ProtectedApiController {
            @GetMapping("/api/protected")
            String protectedEndpoint(Authentication authentication, HttpServletRequest request) {
                request.setAttribute("protectedHit", Boolean.TRUE);
                return "protected";
            }

            @GetMapping("/api/external/v1/echo")
            String externalEcho() {
                return "echo";
            }
        }
    }
}
