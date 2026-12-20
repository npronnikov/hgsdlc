package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = OwnerPersistenceContextPostgresTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class OwnerPersistenceContextPostgresTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private ApplicationContext context;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transaction;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Test
    void coreRegistersOwnerPersistenceAndFencesTransitionsAfterReplacement() {
        var registries = context.getBeansOfType(WorkerRegistryRepository.class);
        var queues = context.getBeansOfType(RunWorkerQueueRepository.class);
        assertThat(registries).containsOnlyKeys("workerRegistryRepositoryImpl");
        assertThat(queues).containsOnlyKeys("runWorkerQueueRepositoryImpl");
        var registry = registries.get("workerRegistryRepositoryImpl");
        var queue = queues.get("runWorkerQueueRepositoryImpl");

        var owner = new Identity("owner", UUID.randomUUID());
        var endpoint = URI.create("http://owner:8080");
        var binding = UUID.randomUUID();
        assertThat(registry.insertStarting(new Registration(owner, endpoint, "/workspace/owner", "profile", 1, binding)))
                .isTrue();
        markReady(registry, owner);
        assertThat(registry.findRoutes()).containsExactly(new WorkerRegistryRepository.Route(owner, endpoint, State.READY));

        var runId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO runs(id, worker_id, project_id, target_branch, flow_canonical_name, flow_snapshot_json,
                    status, current_node_id, feature_request, created_by, created_at, work_branch, gate_mode,
                    launch_source, publish_status)
                VALUES (?, ?, ?, 'main', 'fixture@1', '{}', 'CREATED', 'start', 'fixture', 'test', clock_timestamp(), 'work',
                    'REQUIRE_ALL_GATES', 'BENCHMARK', 'PENDING')
                """, runId, owner.workerId(), UUID.randomUUID());
        assertThat(queue.findOwner(runId)).contains(owner.workerId());
        assertThat(queue.findDispatchable(owner, runId)).isEmpty();

        jdbc.update("UPDATE runs SET status = 'QUEUED' WHERE id = ?", runId);
        var fence = queue.findDispatchable(owner, runId).orElseThrow().fence();
        assertThat(queue.findDispatchable(new Identity("other-owner", UUID.randomUUID()), runId)).isEmpty();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(fence, RunStatus.QUEUED)))
                .isTrue();

        var replacement = new Identity(owner.workerId(), UUID.randomUUID());
        assertThat(registry.replaceStarting(
                new Registration(replacement, endpoint, "/workspace/owner", "profile", 1, binding), owner.incarnationId()))
                .isTrue();
        markReady(registry, replacement);

        assertThat(queue.findDispatchable(owner, runId)).isEmpty();
        assertThat(transaction.<Boolean>execute(status -> queue.lockForTransition(fence, RunStatus.QUEUED)))
                .isFalse();
        assertThat(queue.findDispatchable(replacement, runId).orElseThrow().fence().incarnationId())
                .isEqualTo(replacement.incarnationId());
    }

    @Test
    void coreResolvesAnAliasedRunRepository() {
        var repositories = context.getBeansOfType(RunRepositoryRepository.class);
        assertThat(repositories).containsOnlyKeys("runRepositoryRepository");
        var repository = repositories.get("runRepositoryRepository");
        var runId = UUID.randomUUID();
        var now = Instant.now();
        repository.saveAll(List.of(RunRepositoryEntity.builder()
                .id(UUID.randomUUID()).runId(runId).alias("backend").repoUrl("https://example.test/backend.git")
                .targetBranch("main").workBranch("work").createdAt(now).updatedAt(now)
                .build()));

        assertThat(repository.findByRunIdAndAlias(runId, "backend"))
                .map(RunRepositoryEntity::getWorkBranch).contains("work");
    }

    @Test
    void coreReadsPersistedRuntimeSettings() {
        var repositories = context.getBeansOfType(SettingsRepository.class);
        assertThat(repositories).containsOnlyKeys("settingsRepository");
        var repository = repositories.get("settingsRepository");
        var key = "runtime.worker.registry-refresh-interval";
        repository.save(SystemSetting.builder().settingKey(key).settingValue("30s").updatedAt(Instant.now()).build());

        assertThat(repository.findById(key)).map(SystemSetting::getSettingValue).contains("30s");
    }

    private static void markReady(WorkerRegistryRepository registry, Identity owner) {
        assertThat(registry.recordSettingsApplied(owner, 1, 1)).isTrue();
        assertThat(registry.markReady(owner, 1)).isTrue();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(RuntimePersistenceConfiguration.class)
    static class TestApplication {
    }
}
