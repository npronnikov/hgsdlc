package ru.hgd.sdlc;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ContextLoadsTest {
    @Test
    void contextLoads() {
        // context startup test
    }
}
