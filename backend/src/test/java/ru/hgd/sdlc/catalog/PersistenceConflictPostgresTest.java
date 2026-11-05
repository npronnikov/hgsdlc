package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.catalog.TagProvisioningAdapter;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 7.3: opt-in PostgreSQL-фикстуры для SQLState/constraint classification,
 * varchar/U+0000 и race cases на реальной СУБД. Запускается только при наличии
 * Docker (@Testcontainers disabledWithoutDocker); основной H2-прогон `./gradlew test`
 * Docker не требует. Статус: эти проверки — дополнительная гарантия паритета с
 * production, отсутствие Docker помечает их skipped, а не failed.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@DirtiesContext
class PersistenceConflictPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private WorkflowRepository flows;
    @Autowired
    private TagProvisioningAdapter tagProvisioning;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private FlowVersion flow(String canonicalName) {
        return FlowVersion.builder()
                .id(UUID.randomUUID())
                .flowId(canonicalName.split("@")[0])
                .version("1.0")
                .canonicalName(canonicalName)
                .status(FlowStatus.DRAFT)
                .lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .title("pg race test")
                .startNodeId("start")
                .codingAgent("codex")
                .flowYaml("id: pg-race\n")
                .savedBy("tester")
                .savedAt(Instant.now())
                .build();
    }

    private static String sqlStateOf(DataIntegrityViolationException ex) {
        Throwable root = ex.getMostSpecificCause();
        return root instanceof SQLException sql ? sql.getSQLState() : "";
    }

    // 23505 unique violation на реальном PostgreSQL классифицируется в 409
    @Test
    void postgresUniqueViolationClassifiesAsConflict() {
        String canonical = "pg-p01-" + UUID.randomUUID() + "@1.0";
        flows.save(flow(canonical));
        assertThatThrownBy(() -> flows.save(flow(canonical)))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("created concurrently");
    }

    // 22001 string data right truncation — DIVE (5xx), не конфликт
    @Test
    void postgresRejectsOverlongVarchar() {
        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into flows (id, flow_id, version, canonical_name, status, title, start_node_id,"
                        + " flow_yaml, saved_by, saved_at) values (?, ?, '1.0', ?, 'DRAFT', ?, 'start',"
                        + " 'id: x', 'tester', now())",
                UUID.randomUUID(), "pg-varchar", "pg-varchar-" + UUID.randomUUID() + "@1.0",
                "t".repeat(300)))
                .isInstanceOfSatisfying(DataIntegrityViolationException.class,
                        ex -> assertThat(sqlStateOf(ex)).isEqualTo("22001"));
    }

    // PostgreSQL не принимает U+0000 в text (22021) — отклоняется до прикладной логики
    @Test
    void postgresRejectsNullCharacterInText() {
        assertThatThrownBy(() -> jdbcTemplate.update(
                "insert into flows (id, flow_id, version, canonical_name, status, title, start_node_id,"
                        + " flow_yaml, saved_by, saved_at) values (?, ?, '1.0', ?, 'DRAFT', ?, 'start',"
                        + " 'id: x', 'tester', now())",
                UUID.randomUUID(), "pg-nul", "pg-nul-" + UUID.randomUUID() + "@1.0",
                "bad" + (char) 0 + "name"))
                .isInstanceOfSatisfying(DataIntegrityViolationException.class,
                        ex -> assertThat(sqlStateOf(ex)).isEqualTo("22021"));
    }

    // гонка get-or-create на реальном PostgreSQL: проигравший не падает, строка одна
    @Test
    void postgresTagRaceResolvesToSingleRow() throws Exception {
        String code = "pg-p01-tag-" + UUID.randomUUID();
        var executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Callable<Void> insert = () -> {
                start.await();
                tagProvisioning.createTags(List.of(TagEntity.builder().code(code).name(code)
                        .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
                return null;
            };
            var first = executor.submit(insert);
            var second = executor.submit(insert);
            start.countDown();
            assertThatCode(() -> {
                first.get(15, TimeUnit.SECONDS);
                second.get(15, TimeUnit.SECONDS);
            }).doesNotThrowAnyException();
            assertThat(jdbcTemplate.queryForObject(
                    "select count(*) from tags where code = ?", Integer.class, code)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }
}
