package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles(value = "test", inheritProfiles = false)
@ContextConfiguration(inheritInitializers = false)
@SpringBootTest(classes = ApiApplication.class, properties = {"hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false"})
@Import(RunListReadTest.SqlCounterConfig.class)
class RunListReadPostgresTest extends RunListReadTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @BeforeEach
    void verifyPostgresDatabase() {
        assertThat(RuntimePersistenceDialect.from(jdbcTemplate))
                .isEqualTo(RuntimePersistenceDialect.POSTGRESQL);
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }
}
