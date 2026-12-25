package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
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
import ru.hgd.sdlc.application.publication.PublicationTxService;
import ru.hgd.sdlc.application.publication.port.out.PublicationRepository;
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
import ru.hgd.sdlc.testing.postgres.TestPostgres;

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

@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
@ActiveProfiles("test")
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=false",
        "hgsdlc.worker.execution-profile-key=cleanup-test"
})
class CatalogPublicationGuardPostgresTest {
    private static final String OLD_REPO = "https://example.test/team/old-repo.git";
    private static final String REPLACEMENT = "https://example.test/team/replacement.git";

    @Container
    static final PostgreSQLContainer<?> DATABASE = TestPostgres.migratedDatabase();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        WorkerSchemaTestDatabase.migrate(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired SettingsService settings;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ScmProviderConfigService providers;
    @Autowired PublicationTxService publications;
    @Autowired PublicationRepository publicationRecords;
    @Autowired SkillRepository skills;
    @Autowired SkillService skillService;
    @Autowired ru.hgd.sdlc.application.settings.CatalogOperations operations;

    @BeforeEach
    void resetCatalog() {
        jdbc.update("DELETE FROM publication_jobs");
        jdbc.update("DELETE FROM publication_requests");
        jdbc.update("UPDATE system_settings SET setting_value = '' WHERE setting_key = ?",
                SettingsService.CATALOG_SCM_PROVIDER_ID_KEY);
        setRepo(OLD_REPO);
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

        if (merged) {
            publications.completePrMerge(request, publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst(), "main", "merged-sha");
        } else {
            publications.failPrMerge(request, publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst(), PublicationJob.PR_CLOSED_STEP, PublicationJob.PR_CLOSED_ERROR);
            assertThat(publicationRecords.findJobsByRequestIdOrderByCreatedAtDesc(request.getId()).getFirst().getStep())
                    .isEqualTo(PublicationJob.PR_CLOSED_STEP);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM publication_requests WHERE id = ?", String.class, request.getId()))
                .isEqualTo(merged ? "PUBLISHED" : "FAILED");
        setRepo(REPLACEMENT);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(REPLACEMENT);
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
    void uncertainPushPreventsCatalogSettingsChange() {
        var request = request(PublicationStatus.FAILED);
        addJob(request, "FAILED", "push_branch", 1, "publish/push", null, "catalog-destination-v1:fixture");

        assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
        assertThat(settings.getCatalogRepoUrl()).isEqualTo(OLD_REPO);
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
                + "mirror-key:abcd1234" + "\n" + target;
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
        try (var lease = operations.tryAcquire(ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind.PUBLISH).orElseThrow()) {
            var job = publications.startSkillPublish(skill, request, "test");
            assertThat(job.getStep()).isEqualTo("catalog_prepare");
            assertThatThrownBy(() -> setRepo(REPLACEMENT)).isInstanceOf(ConflictException.class);
            publications.failSkillPublish(skill, request, job, "Catalog preparation failed");
        }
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
                    try (var lease = operations.tryAcquire(ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind.PUBLISH).orElseThrow()) {
                        var reservation = publications.startSkillPublish(skill, request, "test");
                        assertThat(reservation.getStep()).isEqualTo("catalog_prepare");
                        return settings.getCatalogRepoUrl();
                    }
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
                var admission = executor.submit(() -> {
                    try (var lease = operations.tryAcquire(ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind.PUBLISH).orElseThrow()) {
                        return publications.startSkillPublish(skill, request, "test");
                    }
                });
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

}
