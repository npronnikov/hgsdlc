package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.auth.command.LoginCommand;
import ru.hgd.sdlc.application.auth.port.in.AuthCommandUseCase;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "hgsdlc.test.worker-fixture=legacy",
                "spring.datasource.url=jdbc:h2:mem:auth_local_seed;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
                "spring.liquibase.enabled=true",
                "spring.liquibase.change-log=classpath:db/changelog/test-legacy-runtime-schema.yaml",
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        }
)
@ActiveProfiles("local")
@DirtiesContext
class LocalSeedProfileIntegrationTest {
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private SeedUserInitializer initializer;
    @Autowired
    private AuthCommandUseCase authCommandUseCase;

    @Test
    void localProfileCreatesSafeSeedUsersAndReusesThemOnRerun() {
        assertEquals(
                Set.of("admin", "flow_configurator", "product_owner", "team_member"),
                userRepository.findAllByOrderByCreatedAtAsc().stream()
                        .map(User::getUsername)
                        .collect(Collectors.toSet())
        );
        assertEquals("flow_configurator", authCommandUseCase
                .login(new LoginCommand("flow_configurator", "admin"))
                .session().getUser().getUsername());
        User existing = userRepository.findByUsername("flow_configurator").orElseThrow();

        initializer.run(new org.springframework.boot.DefaultApplicationArguments());
        initializer.run(new org.springframework.boot.DefaultApplicationArguments());

        assertEquals(existing.getId(), userRepository.findByUsername("flow_configurator").orElseThrow().getId());
        assertEquals(4, userRepository.findAllByOrderByCreatedAtAsc().size());
        assertEquals("flow_configurator", authCommandUseCase
                .login(new LoginCommand("flow_configurator", "admin"))
                .session().getUser().getUsername());
    }
}
