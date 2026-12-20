package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = SharedCoreSecurityContextTest.TestApplication.class, properties = {
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "spring.datasource.url=jdbc:h2:mem:core_security;MODE=PostgreSQL",
        "spring.datasource.username=sa",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureMockMvc
class SharedCoreSecurityContextTest {
    @Autowired
    private ApplicationContext context;

    @Autowired
    private MockMvc mvc;

    @Test
    void coreRegistersTheAuthenticationUseCases() {
        assertThat(context.getBeansOfType(AuthQueryUseCase.class)).containsOnlyKeys("authService");
        assertThat(context.getBeansOfType(ApiKeyQueryUseCase.class)).containsOnlyKeys("apiKeyService");
    }

    @Test
    void coreRegistersLaunchAttachmentPreparation() {
        assertThat(context.getBeansOfType(RunUserFilePreparation.class)).hasSize(1);
    }

    @Test
    void coreRegistersTheWorkerFenceHealthIndicatorUnderItsActuatorName() {
        assertThat(context.getBeansOfType(WorkerWriterFenceHealthIndicator.class)).containsOnlyKeys("workerWriterFence");
    }

    @Test
    void coreUsesTheSharedErrorEnvelopeForUnauthenticatedRequests() throws Exception {
        mvc.perform(get("/api/auth-probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("unauthorized"));
    }

    @Test
    void coreAuthenticatesAnOpaqueSessionStoredInTheSharedSchema() throws Exception {
        String username = "core-security-fixture";
        String password = "core-security-test-password";
        var encoder = context.getBean(PasswordEncoder.class);
        context.getBean(UserRepository.class).save(User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .enabled(true)
                .createdAt(Instant.now())
                .passwordHash(encoder.encode(password))
                .build());
        var login = context.getBean(AuthCommandUseCase.class).login(new LoginCommand(username, password));

        mvc.perform(get("/api/auth-probe").header(HttpHeaders.AUTHORIZATION, "Bearer " + login.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value(username));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({RuntimeCompositionConfiguration.class, AuthProbeController.class})
    static class TestApplication {
    }

    @RestController
    static class AuthProbeController {
        @GetMapping("/api/auth-probe")
        Map<String, String> probe(@AuthenticationPrincipal User user) {
            return Map.of("username", user.getUsername());
        }
    }
}
