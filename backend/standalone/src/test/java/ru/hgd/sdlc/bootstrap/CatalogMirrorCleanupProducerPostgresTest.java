package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.command.SaveSkillCommand;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
import ru.hgd.sdlc.application.settings.CatalogMirrorAccess;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanup;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.publication.PublicationEntityType;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@SpringBootTest(classes = HgdSdlcApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.test.worker-fixture=v2",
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
    @Autowired ScmProviderConfigService providers;
    @Autowired PublicationTxService publications;
    @Autowired PublicationRepository publicationRecords;
    @Autowired SkillRepository skills;
    @Autowired SkillService skillService;
    private Identity owner;

    @BeforeEach
    void seedOwner() {
        jdbc.update("DELETE FROM publication_jobs");
        jdbc.update("DELETE FROM publication_requests");
        jdbc.update("DELETE FROM workspace_cleanup_jobs");
        jdbc.update("DELETE FROM run_workers");
        jdbc.update("UPDATE system_settings SET setting_value = '' WHERE setting_key = ?",
                SettingsService.CATALOG_SCM_PROVIDER_ID_KEY);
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

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void legacyPrBlocksCatalogReplacementUntilItIsMergedOrClosed(boolean merged) {
        var request = request(PublicationStatus.PUBLISHING);
        addJob(request, "COMPLETED", "completed", 1, "publish/legacy", "https://example.test/team/old-repo/pull/42", null);
        String revision = revision();

        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(OLD_REPO);
        assertThat(revision()).isEqualTo(revision);
        assertThat(queue.find(job(OLD_REPO))).isEmpty();

        if (merged) {
            publications.completePrMerge(request, "main", "merged-sha");
        } else {
            publications.failPrMerge(request, publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst());
            assertThat(publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst().getStep())
                    .isEqualTo(PublicationJob.PR_CLOSED_STEP);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM publication_requests WHERE id = ?", String.class, request.getId()))
                .isEqualTo(merged ? "PUBLISHED" : "FAILED");
        setRepo(REPLACEMENT);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
        assertThat(queue.find(job(OLD_REPO))).contains(job(OLD_REPO));
    }

    @Test
    void savedTargetProtectsItsDestinationWhileAllowingUnrelatedEditsAndCredentialsRotation() {
        String endpoint = "https://example.test/api";
        UUID selected = providers.create("Catalog " + UUID.randomUUID(), "github", endpoint, "bot", "old").id();
        UUID unrelated = providers.create("Unrelated " + UUID.randomUUID(), "github", endpoint, "other", "old").id();
        setCatalog(null, null, selected, null);
        var request = request(PublicationStatus.PUBLISHING);
        String binding = "catalog-pr-target-v1:" + selected + ":" + ChecksumUtil.sha256("github\n" + endpoint) + ":main";
        addJob(request, "COMPLETED", "completed", 1, "publish/saved", "https://example.test/team/old-repo/pull/42", binding);

        setCatalog("  " + OLD_REPO + "  ", " main ", selected, false);
        assertThat(settings.getRuntimeSettings().catalogVerifyChecksum()).isFalse();
        providers.update(selected, "Renamed Catalog " + selected, " GitHub ", endpoint + "/", "new-bot", "rotated");
        providers.update(unrelated, "Renamed Unrelated " + unrelated, "gitlab", "https://new.example.test", "", null);
        String revision = revision();

        assertThatThrownBy(() -> setCatalog(null, "release", null, null)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> setCatalog(null, null, unrelated, null)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> providers.update(selected, "Catalog " + selected,
                "gitlab", endpoint, "", null)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> providers.update(selected, "Catalog " + selected,
                "github", "https://new.example.test", "", null)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> providers.delete(selected, "test")).isInstanceOf(ConflictException.class);
        assertThat(revision()).isEqualTo(revision);
        assertThat(settings.getRuntimeSettings().catalogScmProviderId()).isEqualTo(selected);
        assertThat(settings.getRuntimeSettings().catalogDefaultBranch()).isEqualTo("main");
        assertThat(providers.getRequired(selected)).satisfies(provider -> {
            assertThat(provider.getApiBaseUrl()).isEqualTo(endpoint);
            assertThat(provider.getApiToken()).isEqualTo("rotated");
        });
        providers.delete(unrelated, "test");
    }

    @Test
    void ambiguousPrCreationBlocksChangesUntilTheLatestAttemptHasAKnownOutcome() {
        var request = request(PublicationStatus.FAILED);
        addJob(request, "FAILED", "create_pr", 1, "publish/maybe", null, "catalog-destination-v1:fixture");

        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);

        addJob(request, "FAILED", "failed", 2, "publish/local-failure", null, "catalog-destination-v1:fixture");
        setRepo(REPLACEMENT);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
    }

    @Test
    void failedPushBeforePrIntentAllowsCatalogSettingsToChange() {
        var request = request(PublicationStatus.FAILED);
        addJob(request, "FAILED", "push_branch", 1, "publish/push", null, "catalog-destination-v1:fixture");

        setRepo(REPLACEMENT);

        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"organization", "team"})
    void unresolvedPrIntentPreventsResubmittingTheSameFailedDraft(String scope) {
        var request = request(PublicationStatus.FAILED);
        var draft = skill(request, "organization");
        addJob(request, "FAILED", "create_pr", 1, "publish/maybe", null, "catalog-destination-v1:fixture");

        assertThatThrownBy(() -> skillService.save(resubmit(draft, scope))).isInstanceOf(ConflictException.class)
                .hasMessageContaining("reconcile its pull request");
        assertThat(skills.findFirstBySkillIdAndVersionOrderBySavedAtDesc(draft.getSkillId(), draft.getVersion()))
                .get().satisfies(saved -> assertThat(saved.getScope()).isEqualTo("organization"));
        assertThat(requestStatus(request)).isEqualTo("FAILED");
        assertThat(attempts(request)).isEqualTo(1);
        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
    }

    @Test
    void requestAlreadyResetToPendingCannotHideOrSupersedeUnresolvedPrIntent() {
        var request = request(PublicationStatus.PENDING_APPROVAL);
        addJob(request, "FAILED", "create_pr", 1, "publish/maybe", null, "catalog-destination-v1:fixture");

        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> publications.approveRequest(request, catalogUser("reviewer")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("reconcile its pull request");
        assertThat(requestStatus(request)).isEqualTo("PENDING_APPROVAL");
        assertThat(attempts(request)).isEqualTo(1);
    }

    @Test
    void aRecordedPrUrlProtectsTheCatalogEvenWhenTheJobStoppedAtPushBranch() {
        var request = request(PublicationStatus.FAILED);
        addJob(request, "FAILED", "push_branch", 1, "publish/with-pr", "https://example.test/team/old-repo/pull/42",
                "catalog-destination-v1:fixture");

        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
    }

    @Test
    void aPendingReceiptProtectsItsFormerProviderWhenAnotherIsSelected() {
        UUID selected = providers.create("Catalog " + UUID.randomUUID(), "github", "https://current.example.test", "", "token").id();
        String oldEndpoint = "https://example.test/api";
        UUID original = providers.create("Former Catalog " + UUID.randomUUID(), "github", oldEndpoint, "", "token").id();
        setCatalog(null, null, selected, null);
        var request = request(PublicationStatus.PUBLISHING);
        String target = "catalog-pr-target-v1:" + original + ":" + ChecksumUtil.sha256("github\n" + oldEndpoint) + ":main";
        String metadata = "catalog-destination-v1:fixture\n"
                + CatalogMirrorAccess.publicationMirrorBinding(job(OLD_REPO).targetKey()) + "\n" + target;
        addJob(request, "COMPLETED", "completed", 1, "publish/saved", "https://example.test/team/old-repo/pull/42", metadata);

        providers.update(original, "Former " + original, "github", oldEndpoint, "new-bot", "rotated");
        assertThatThrownBy(() -> providers.update(original, "Former " + original, "github", "https://different.example.test",
                "new-bot", null)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> providers.delete(original, "test")).isInstanceOf(ConflictException.class);
    }

    @Test
    void closureRecordedByAnOlderVersionStillAllowsResubmissionAndSettingsChanges() {
        var request = request(PublicationStatus.FAILED);
        jdbc.update("UPDATE publication_requests SET last_error = ? WHERE id = ?", PublicationJob.PR_CLOSED_ERROR, request.getId());
        var draft = skill(request, "organization");
        addJob(request, "COMPLETED", "completed", 1, "publish/closed", "https://example.test/team/old-repo/pull/42", null);

        skillService.save(resubmit(draft, "organization"));
        setRepo(REPLACEMENT);

        assertThat(requestStatus(request)).isEqualTo("PENDING_APPROVAL");
        assertThat(publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst().getStep())
                .isEqualTo(PublicationJob.PR_CLOSED_STEP);
    }

    @Test
    void aPublicationThatFailsBeforeSendingAPrRequestReleasesTheReservation() {
        var request = request(PublicationStatus.APPROVED);
        var skill = skill(request, "organization");
        var job = publications.startSkillPublish(skill, request, "test");

        assertThat(job.getStep()).isEqualTo("catalog_prepare");
        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);

        publications.failSkillPublish(skill, request, job, "Catalog mirror preparation failed");
        setRepo(REPLACEMENT);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
    }

    @Test
    void settingsCommitBeforeOrganizationPublicationIsAdmitted() throws Exception {
        var request = request(PublicationStatus.APPROVED);
        var skill = skill(request, "organization");
        var transaction = new TransactionTemplate(transactions);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var admitted = transaction.execute(status -> {
                int settingsPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                setRepo(REPLACEMENT);
                var pending = executor.submit(() -> {
                    var reservation = publications.startSkillPublish(skill, request, "test");
                    assertThat(reservation.getStep()).isEqualTo("catalog_prepare");
                    return settings.getCatalogRepoUrl();
                });
                await().atMost(Duration.ofSeconds(5)).until(() -> blockedBy(settingsPid).isPresent());
                return pending;
            });
            assertThat(admitted.get(5, TimeUnit.SECONDS)).isEqualTo(REPLACEMENT);
        }
    }

    @Test
    void publicationCommitsItsReservationBeforeWaitingCatalogSettingsMutation() throws Exception {
        var request = request(PublicationStatus.APPROVED);
        var skill = skill(request, "organization");
        var transaction = new TransactionTemplate(transactions);
        var settingsPid = new CompletableFuture<Integer>();
        String revision = revision();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var pendingSettings = transaction.execute(status -> {
                int requestPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                jdbc.queryForObject("SELECT id FROM publication_requests WHERE id = ? FOR UPDATE", UUID.class, request.getId());
                var admission = executor.submit(() -> publications.startSkillPublish(skill, request, "test"));
                int publicationPid = await().atMost(Duration.ofSeconds(5)).until(() -> blockedBy(requestPid), Optional::isPresent)
                        .orElseThrow();
                var mutation = executor.submit(() -> transaction.executeWithoutResult(inner -> {
                    settingsPid.complete(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
                    setRepo(REPLACEMENT);
                }));
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                    assertThat(settingsPid).isCompleted();
                    assertThat(blockedBy(publicationPid)).contains(settingsPid.join());
                });
                return List.of(admission, mutation);
            });
            pendingSettings.getFirst().get(5, TimeUnit.SECONDS);
            assertThatThrownBy(() -> pendingSettings.getLast().get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(ConflictException.class);
        }
        assertThat(revision()).isEqualTo(revision);
        assertThat(queue.find(job(OLD_REPO))).isEmpty();
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(OLD_REPO);
    }

    @Test
    void teamPublicationLeavesCatalogSettingsAvailableDuringItsDatabaseWork() throws Exception {
        var request = request(PublicationStatus.APPROVED);
        var skill = skill(request, "team");
        var transaction = new TransactionTemplate(transactions);
        try (var executor = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                setRepo(REPLACEMENT);
                var admission = executor.submit(() -> publications.startSkillPublish(skill, request, "test"));
                assertThat(admission).succeedsWithin(Duration.ofSeconds(5))
                        .satisfies(job -> assertThat(job.getStep()).isEqualTo("prepare"));
            });
        }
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
        var request = request(PublicationStatus.PUBLISHING);
        addJob(request, "COMPLETED", "completed", 1, "publish/test", "https://example.test/pr",
                "catalog-destination-v1:fixture\n" + CatalogMirrorAccess.publicationMirrorBinding(mirror.targetKey()));
        return request.getId();
    }

    private PublicationRequest request(PublicationStatus status) {
        UUID id = UUID.randomUUID();
        String entityId = "test-" + id;
        jdbc.update("""
                INSERT INTO publication_requests(id, entity_type, entity_id, version, canonical_name, author,
                    status, created_at, updated_at)
                VALUES (?, 'SKILL', ?, '1.0', ?, 'test', ?, now(), now())
                """, id, entityId, entityId + "@1.0", status.name());
        return PublicationRequest.builder().id(id).entityType(PublicationEntityType.SKILL).entityId(entityId)
                .version("1.0").canonicalName(entityId + "@1.0").author("test").requiredApprovals(1)
                .createdAt(Instant.now()).status(status).build();
    }

    private void addJob(PublicationRequest request, String status, String step, int attempt,
                        String branch, String prUrl, String log) {
        jdbc.update("""
                INSERT INTO publication_jobs(id, request_id, entity_type, entity_id, version, status, step,
                    attempt_no, branch_name, pr_url, log_excerpt, created_at)
                VALUES (?, ?, 'SKILL', ?, '1.0', ?, ?, ?, ?, ?, ?, now())
                """, UUID.randomUUID(), request.getId(), request.getEntityId(), status, step, attempt, branch, prUrl, log);
    }

    private SkillVersion skill(PublicationRequest request, String scope) {
        return skills.save(SkillVersion.builder().id(UUID.randomUUID()).skillId(request.getEntityId())
                .version(request.getVersion()).canonicalName(request.getCanonicalName()).scope(scope)
                .status(SkillStatus.DRAFT).approvalStatus(SkillApprovalStatus.APPROVED).publicationStatus(request.getStatus())
                .skillMarkdown("# Test").name("Test").description("Test").codingAgent(SkillProvider.QWEN)
                .savedAt(Instant.now()).savedBy("test").build());
    }

    private SaveSkillCommand resubmit(SkillVersion draft, String scope) {
        return new SaveSkillCommand(draft.getSkillId(), "Updated", "Updated draft", draft.getSkillId(), "qwen",
                "TEAM01", "BACK", List.of(), "code", scope, null, null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", "---\nname: updated\ndescription: Updated draft\ncoding_agent: qwen\n---\n# Updated", false)),
                true, false, draft.getVersion(), draft.getResourceVersion(), catalogUser("test"));
    }

    private User catalogUser(String username) {
        return User.builder().id(UUID.randomUUID()).username(username).roles(Set.of(Role.FLOW_CONFIGURATOR)).build();
    }

    private String requestStatus(PublicationRequest request) {
        return jdbc.queryForObject("SELECT status FROM publication_requests WHERE id = ?", String.class, request.getId());
    }

    private int attempts(PublicationRequest request) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM publication_jobs WHERE request_id = ?", Integer.class, request.getId());
    }

    private Optional<Integer> blockedBy(int blockerPid) {
        return jdbc.query("""
                SELECT pid FROM pg_stat_activity WHERE CAST(? AS integer) = ANY(pg_blocking_pids(pid))
                """, (row, index) -> row.getInt(1), blockerPid).stream().findFirst();
    }

    private String revision() {
        return jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key = ?",
                String.class, SystemSettingStore.SETTINGS_REVISION_KEY);
    }

    private void setRepo(String url) {
        setCatalog(url, "main", null, true);
    }

    private void setCatalog(String url, String branch, UUID provider, Boolean verifyChecksum) {
        settings.updateCatalogSettings(url, branch, verifyChecksum, null, null, null, null,
                null, null, provider, null, null, "test");
    }

    private Job job(String url) {
        Path path = CatalogMirrorAccess.resolvePath(ROOT, url);
        return new Job(OWNER, Kind.CATALOG_MIRROR, path.getFileName().toString(), path);
    }
}
