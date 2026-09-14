package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = "spring.datasource.url=jdbc:h2:mem:auth_local_seed;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
)
@ActiveProfiles("local")
@DirtiesContext
class LocalSeedProfileIntegrationTest {
    @Autowired
    private UserRepository userRepository;

    @Test
    void localProfileCreatesDevelopmentSeedUsers() {
        assertEquals(
                Set.of("admin", "flow_configurator", "product_owner", "team_member"),
                userRepository.findAllByOrderByCreatedAtAsc().stream()
                        .map(User::getUsername)
                        .collect(Collectors.toSet())
        );
    }
}
