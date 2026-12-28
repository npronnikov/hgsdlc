package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
// проверяет состав учётных записей первичной настройки целиком: нужен свежий контекст со своей базой —
// соседи по общему контексту создают пользователей
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class TestSeedProfileIntegrationTest {
    @Autowired
    private UserRepository userRepository;

    @Test
    void testProfileCreatesOnlyTestSeedUsers() {
        assertEquals(
                Set.of("admin", "auditor", "test"),
                userRepository.findAllByOrderByCreatedAtAsc().stream()
                        .map(User::getUsername)
                        .collect(Collectors.toSet())
        );
    }
}
