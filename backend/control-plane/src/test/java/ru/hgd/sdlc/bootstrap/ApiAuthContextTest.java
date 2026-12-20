package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.RunWorkerApplicationService;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ApiAuthContextTest.TestApplication.class, properties = {
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "hgsdlc.application.role=api",
        "hgsdlc.worker.execution-profile-key=api-auth",
        "spring.config.import=classpath:scm-defaults.properties",
        "spring.datasource.url=jdbc:h2:mem:api_auth;MODE=PostgreSQL",
        "spring.datasource.username=sa",
        "spring.jpa.hibernate.ddl-auto=validate",
        "runtime.external-gate.inbound-body-cap-bytes=128"
})
@AutoConfigureMockMvc
class ApiAuthContextTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private UserRepository users;

    @Autowired
    private PasswordEncoder encoder;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private ApplicationContext context;

    @Test
    void apiLoadsDurableRunAdmission() {
        assertThat(context.getBeansOfType(OwnedRunAdmission.class)).hasSize(1);
    }

    @Test
    void apiExposesRunOwnerLogAndArtifactRoutes() {
        assertThat(mappings.getHandlerMethods().keySet())
                .flatExtracting(mapping -> mapping.getPatternValues())
                .contains("/api/runs/{runId}/nodes/{nodeExecutionId}/log",
                        "/api/runs/{runId}/artifacts/{artifactVersionId}/content");
    }

    @Test
    void apiExposesGateReviewAndPrStateRoutes() {
        assertThat(mappings.getHandlerMethods().keySet())
                .flatExtracting(mapping -> mapping.getPatternValues())
                .contains("/api/gates/{gateId}/changes", "/api/gates/{gateId}/diff", "/api/runs/{runId}/pr-states");
    }

    @Autowired
    private ScmPrService scm;

    @Test
    void moduleLoadsScmProviderPatternsFromCore() {
        assertThat(scm.parsePrUrl("https://github.com/acme/example/pull/42"))
                .isEqualTo(new PrCoordinates("acme", "example", 42));
    }

    @Test
    void callbackRoutesLoadWithTheApiAndCoreClasspath() throws Exception {
        UUID gateId = UUID.randomUUID();
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("gate_id", gateId))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown gate"));
        mvc.perform(post("/api/external-gates/callback/{runId}/{gateId}", UUID.randomUUID(), gateId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"success\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("unknown gate"));
        mvc.perform(post("/api/external-gates/callback/{providerType}", "jenkins")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(" ".repeat(129)))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("body too large"));
    }

    @Test
    void apiExposesThePublicAuthenticationConfig() throws Exception {
        mvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));
    }

    @Test
    void apiLogsInAndClearsAnOpaqueSession() throws Exception {
        String username = "api-auth-fixture";
        String password = "api-auth-test-password";
        users.save(User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .enabled(true)
                .createdAt(Instant.now())
                .passwordHash(encoder.encode(password))
                .build());
        var login = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.permissions.catalog_view").value(true))
                .andReturn();
        String bearer = "Bearer " + mapper.readTree(login.getResponse().getContentAsString())
                .path("data").path("token").asText();

        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(username));
        mvc.perform(post("/api/auth/logout").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, bearer))
                .andExpect(status().isUnauthorized());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({RuntimeCompositionConfiguration.class, OwnedRunAdmissionConfiguration.class, ApiAuthConfiguration.class,
            ApiRunWorkspaceConfiguration.class, ApiExternalGateCallbackConfiguration.class,
            RunWorkerApplicationService.class})
    static class TestApplication {
    }
}
