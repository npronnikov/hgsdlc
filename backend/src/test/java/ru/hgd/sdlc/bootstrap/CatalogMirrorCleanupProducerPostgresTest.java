package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanup;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.worker.enabled=true", "hgsdlc.worker.schema-v2.enabled=true",
        "hgsdlc.worker.execution-profile-key=cleanup-test"
})
class CatalogMirrorCleanupProducerPostgresTest {
    private static final String OLD_REPO = "https://example.test/team/old-repo.git";
    private static final String REPLACEMENT = "https://example.test/team/replacement.git";
    private static final String OWNER = "mirror-owner";
    private static final String ROOT = "/disposable/f9/catalog";

    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        for (String target : List.of("worker-v2-cutover", "worker-v2-schema")) {
            HgdSdlcApplication.main(new String[] {"--hgsdlc.schema-migrate-only=true", "--hgsdlc.schema-target=" + target,
                    "--spring.datasource.url=" + DATABASE.getJdbcUrl(), "--spring.datasource.username=" + DATABASE.getUsername(),
                    "--spring.datasource.password=" + DATABASE.getPassword()});
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired SettingsService settings;
    @Autowired WorkspaceCleanupQueue queue;
    @Autowired PlatformTransactionManager transactions;
    @Autowired WorkerRegistryRepository registry;
    @Autowired CatalogMirrorCleanup cleanup;
    @Autowired SystemSettingStore systemSettings;
    private Identity owner;

    @BeforeEach
    void seedOwner() {
        jdbc.update("DELETE FROM publication_jobs");
        jdbc.update("DELETE FROM publication_requests");
        jdbc.update("DELETE FROM workspace_cleanup_jobs");
        jdbc.update("DELETE FROM run_workers");
        setRepo(OLD_REPO);
        owner = new Identity(OWNER, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO run_workers (worker_id, incarnation_id, endpoint_uri, state, last_heartbeat_at,
                    capacity, workspace_root, execution_profile_key, catalog_owner)
                VALUES (?, ?, 'http://127.0.0.1:9', 'UNREACHABLE', now(), 0, ?, 'cleanup-test', true)
                """, OWNER, owner.incarnationId(), ROOT);
    }

    @Test
    void retiringAMirrorEnqueuesOnTheOfflineOwnerAndBlocksReuseUntilAcknowledgment() {
        var old = job(OLD_REPO);
        var replacement = job(REPLACEMENT);
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            setRepo(REPLACEMENT);
            assertThat(queue.find(old)).contains(old);
            status.setRollbackOnly();
        });
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(OLD_REPO);
        assertThat(queue.find(old)).isEmpty();

        setRepo(REPLACEMENT);
        assertThat(queue.find(old)).contains(old);
        assertThat(queue.find(replacement)).isEmpty();
        assertThatThrownBy(() -> setRepo(OLD_REPO)).isInstanceOf(ConflictException.class);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
        assertThat(queue.find(replacement)).isEmpty();

        transaction.executeWithoutResult(status -> queue.complete(old));
        setRepo(OLD_REPO);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(OLD_REPO);
        assertThat(queue.find(old)).isEmpty();
        assertThat(queue.find(replacement)).contains(replacement);
    }

    @Test
    void cleanupWaitsForPublicationAndSharesTheMirrorWriterLock() throws Exception {
        var access = localMirrorAccess();
        jdbc.update("UPDATE run_workers SET state = 'READY', last_heartbeat_at = now() WHERE worker_id = ?", OWNER);
        var old = job(OLD_REPO);
        var replacement = job(REPLACEMENT);
        assertThat(access.tryAcquireCleanup(owner, old.path())).isEmpty();

        setRepo(REPLACEMENT);
        assertThat(queue.find(old)).contains(old);
        UUID publication = outstandingPublication(old);
        assertThat(access.tryAcquireCleanup(owner, old.path())).isEmpty();
        assertThat(queue.find(old)).contains(old);

        jdbc.update("UPDATE publication_requests SET status = 'PUBLISHED' WHERE id = ?", publication);
        outstandingPublication(replacement);
        assertThat(access.tryAcquireCleanup(new Identity(OWNER, UUID.randomUUID()), old.path())).isEmpty();
        assertThat(access.tryAcquireCleanup(owner, old.path().resolve("nested"))).isEmpty();

        try (var writer = access.tryAcquire(owner).orElseThrow();
             var executor = Executors.newSingleThreadExecutor()) {
            assertThat(executor.submit(() -> access.tryAcquireCleanup(owner, old.path())).get(5, TimeUnit.SECONDS)).isEmpty();
        }

        jdbc.update("UPDATE run_workers SET state = 'DRAINING' WHERE worker_id = ?", OWNER);
        try (var lease = access.tryAcquireCleanup(owner, old.path()).orElseThrow()) {
            assertThat(lease.workspaceRoot()).isEqualTo(ROOT);
        }
        assertThat(access.tryAcquireCleanup(owner, replacement.path())).isEmpty();
    }

    @Test
    void pendingMirrorBlocksLocalWriteBeforeOpeningTheWorkspace() {
        var access = localMirrorAccess();
        jdbc.update("UPDATE run_workers SET state = 'READY', last_heartbeat_at = now() WHERE worker_id = ?", OWNER);
        var current = job(OLD_REPO);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                queue.enqueue(OWNER, current.kind(), current.targetKey(), current.path()));

        assertThatThrownBy(() -> access.tryAcquire(owner)).isInstanceOf(ConflictException.class);
    }

    private CatalogMirrorAccess localMirrorAccess() {
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(owner);
        when(session.acceptsWork()).thenReturn(true);
        when(session.canAccessOwnedWorkspace()).thenReturn(true);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("session", session);
        beans.registerSingleton("activities", new RunActivityRegistry());
        return new CatalogMirrorAccess(registry, systemSettings, beans.getBeanProvider(WorkerRegistrationSession.class),
                beans.getBeanProvider(RunActivityRegistry.class), "worker", true, Optional.of(cleanup));
    }

    private UUID outstandingPublication(Job mirror) {
        UUID id = UUID.randomUUID();
        String entityId = "test-" + id;
        jdbc.update("""
                INSERT INTO publication_requests(id, entity_type, entity_id, version, canonical_name, author,
                    status, created_at, updated_at)
                VALUES (?, 'SKILL', ?, '1.0', ?, 'test', 'PUBLISHING', now(), now())
                """, id, entityId, entityId + "@1.0");
        jdbc.update("""
                INSERT INTO publication_jobs(id, request_id, entity_type, entity_id, version, status, step,
                    attempt_no, branch_name, pr_url, log_excerpt, created_at)
                VALUES (?, ?, 'SKILL', ?, '1.0', 'COMPLETED', 'completed', 1, 'publish/test', 'https://example.test/pr',
                    ?, now())
                """, UUID.randomUUID(), id, entityId,
                "catalog-destination-v1:fixture\n" + CatalogMirrorAccess.publicationMirrorBinding(mirror.targetKey()));
        return id;
    }

    private void setRepo(String url) {
        settings.updateCatalogSettings(url, "main", true, null, null, null, null, null, null, null, null, null, "test");
    }

    private Job job(String url) {
        Path path = CatalogMirrorAccess.resolvePath(ROOT, url);
        return new Job(OWNER, Kind.CATALOG_MIRROR, path.getFileName().toString(), path);
    }
}
