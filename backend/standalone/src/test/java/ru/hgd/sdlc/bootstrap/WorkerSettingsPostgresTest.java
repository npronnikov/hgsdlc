package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotOwnerRecovery;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupJob;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerRouteDirectory;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerJob;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricSamplerService;
import ru.hgd.sdlc.application.settings.ExecutionSettingsChangedEvent;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.application.settings.command.UpdateCatalogSettingsCommand;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@ActiveProfiles("test")
@DirtiesContext
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
class WorkerSettingsPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.change-log",
                () -> "classpath:db/changelog/test-worker-execution-v2-schema.yaml");
    }

    @Autowired
    SettingsService settings;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ScmProviderConfigService providers;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    WorkerRegistryRepository registry;

    @Autowired
    ExecutionSettingsRevisions revisions;

    @Autowired
    SystemSettingStore systemSettings;

    @Autowired
    MockMvc http;

    @Autowired
    ObjectMapper json;

    @Test
    void settingsValuesAndRevisionRollBackTogether() {
        var before = settings.getRuntimeSettings();
        long revision = revision();

        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            updateTimeout(before.aiTimeoutSeconds() + 1);
            assertThat(revision()).isEqualTo(revision + 1);
            transaction.setRollbackOnly();
        });

        assertThat(revision()).isEqualTo(revision);
        assertThat(settings.getRuntimeSettings().aiTimeoutSeconds()).isEqualTo(before.aiTimeoutSeconds());
    }

    @Test
    void concurrentRuntimeAndCatalogUpdatesEachAdvanceTheRevision() throws Exception {
        long revision = revision();
        var start = new CountDownLatch(1);
        var observedRevisions = new ConcurrentLinkedQueue<Long>();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var runtime = executor.submit(() -> recordRevision(start, observedRevisions, () -> updateTimeout(42)));
            var catalog = executor.submit(() -> recordRevision(start, observedRevisions, () -> settings.updateCatalogSettings(
                    new UpdateCatalogSettingsCommand(null, "release", null, null, null, null, null, null,
                            null, null, null, null, "test"))));
            start.countDown();
            runtime.get(15, TimeUnit.SECONDS);
            catalog.get(15, TimeUnit.SECONDS);
        }
        assertThat(observedRevisions).containsExactlyInAnyOrder(revision + 1, revision + 2);
        assertThat(revision()).isEqualTo(revision + 2);
        var after = settings.getRuntimeSettings();
        assertThat(after.aiTimeoutSeconds()).isEqualTo(42);
        assertThat(after.catalogDefaultBranch()).isEqualTo("release");
    }

    @Test
    void slowListenerKeepsAdmissionClosedWhileHeartbeatsContinue() throws Exception {
        var session = registerWorker("slow-settings", "/slow-settings");
        var identity = session.identity();
        long desired = revision();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var applier = new WorkerSettingsApplier(revisions, session, registry, event -> {
            assertThat(event).isInstanceOf(RuntimeSettingsUpdatedEvent.class);
            entered.countDown();
            try {
                assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        });

        try (var executor = Executors.newSingleThreadExecutor()) {
            var applying = executor.submit(applier::refresh);
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var before = registry.findByWorkerId(identity.workerId()).orElseThrow();
                assertThat(session.heartbeat()).isTrue();
                var heartbeat = registry.findByWorkerId(identity.workerId()).orElseThrow();
                assertThat(heartbeat.lastHeartbeatAt()).isAfter(before.lastHeartbeatAt());
                assertThat(heartbeat.settingsAppliedRevision()).isEqualTo(-1);
                assertThat(session.publishReady(desired, ignored -> true)).isFalse();
            } finally {
                release.countDown();
            }
            applying.get(5, TimeUnit.SECONDS);
        }

        assertThat(session.publishReady(desired, ignored -> true)).isTrue();
        var applied = registry.findByWorkerId(identity.workerId()).orElseThrow();
        assertThat(applied.settingsAppliedRevision()).isEqualTo(desired);
        assertThat(applied.settingsApplyJson()).contains("applied_at");
    }

    @Test
    void failingSettingsApplyIsIneligibleUntilAWorkerAppliesTheRevision() {
        var session = registerWorker("failing-settings", "/failing-settings");
        var identity = session.identity();
        new WorkerSettingsApplier(revisions, session, registry, ignored -> {}).refresh();
        long previous = revision();
        assertThat(session.publishReady(previous, ignored -> true)).isTrue();

        updateTimeout(settings.getRuntimeSettings().aiTimeoutSeconds() + 1);
        long desired = revision();
        new WorkerSettingsApplier(revisions, session, registry, event -> {
            throw new IllegalArgumentException("credential-like value");
        }).refresh();

        var failed = registry.findByWorkerId(identity.workerId()).orElseThrow();
        assertThat(failed.settingsAppliedRevision()).isEqualTo(previous);
        assertThat(failed.settingsApplyJson()).contains("SETTINGS_APPLY_FAILED").doesNotContain("credential-like value");
        new TransactionTemplate(transactions).executeWithoutResult(transaction ->
                assertThat(registry.lockAssignableWorkers("settings-profile", desired, Duration.ofMinutes(2)))
                        .doesNotContain(identity));

        new WorkerSettingsApplier(revisions, session, registry, ignored -> {}).refresh();
        assertThat(registry.findByWorkerId(identity.workerId()).orElseThrow().settingsAppliedRevision())
                .isEqualTo(desired);
    }

    @Test
    void replacedIncarnationCannotAcknowledgeSuccessOrFailure() {
        var first = registerWorker("replaced-settings", "/replaced-settings");
        var replacement = registerWorker("replaced-settings", "/replaced-settings");
        long desired = revision();
        assertThat(registry.recordSettingsApplied(first.identity(), desired, 20)).isFalse();
        assertThat(registry.recordSettingsApplyFailure(first.identity(), desired)).isFalse();
        var current = registry.findByWorkerId(first.identity().workerId()).orElseThrow();
        assertThat(current.registration().identity()).isEqualTo(replacement.identity());
        assertThat(current.settingsAppliedRevision()).isEqualTo(-1);
        assertThat(current.settingsApplyJson()).isNull();
    }

    @Test
    void committedRefreshBurstCannotStarveHeartbeatTimer() throws Exception {
        var wiring = new WorkerRuntimeTimersConfiguration();
        var store = mock(SettingsRepository.class);
        when(store.findById("runtime.worker.heartbeat-interval"))
                .thenReturn(Optional.of(SystemSetting.builder().settingValue("10ms").build()));
        var session = mock(WorkerRegistrationSession.class);
        var lifecycle = mock(WorkerRuntimeLifecycle.class);
        var heartbeatCount = new AtomicInteger();
        when(session.heartbeat()).thenAnswer(ignored -> {
            heartbeatCount.incrementAndGet();
            return true;
        });
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var lock = new Object();
        doAnswer(ignored -> {
            synchronized (lock) {
                entered.countDown();
                release.await();
            }
            return null;
        }).when(lifecycle).refreshSettings();

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(JobRegistry.class, () -> new JobRegistry(context));
            context.registerBean(ScheduledTaskRegistrar.class, () -> wiring.ownedWorkerTimers(store, registry,
                    session, mock(OwnedRunDispatcher.class), new WorkerRouteDirectory(registry),
                    mock(FailureSnapshotOwnerRecovery.class), lifecycle, context.getBean(JobRegistry.class)));
            context.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsPolling(
                    lifecycle::refreshSettings, mock(SettingsRepository.class), "60s"));
            context.refresh();
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                var tx = new TransactionTemplate(transactions);
                for (int i = 0; i < 8; i++) {
                    tx.executeWithoutResult(transaction -> context.publishEvent(new ExecutionSettingsChangedEvent()));
                }
                int afterBurst = heartbeatCount.get();
                await().atMost(Duration.ofSeconds(2)).until(() -> heartbeatCount.get() >= afterBurst + 5);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void rolledBackSettingsSignalDoesNotRequestAnImmediatePoll() throws Exception {
        var firstPoll = new CountDownLatch(1);
        var committedPoll = new CountDownLatch(1);
        var refreshCount = new AtomicInteger();
        var polling = spy(new WorkerSettingsPolling(() -> {
            if (refreshCount.incrementAndGet() == 1) {
                firstPoll.countDown();
            } else {
                committedPoll.countDown();
            }
        }, mock(SettingsRepository.class), "60s"));

        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(WorkerSettingsPolling.class, () -> polling);
            context.refresh();

            assertThat(firstPoll.await(5, TimeUnit.SECONDS)).isTrue();
            var tx = new TransactionTemplate(transactions);
            tx.executeWithoutResult(transaction -> {
                context.publishEvent(new ExecutionSettingsChangedEvent());
                transaction.setRollbackOnly();
            });
            verify(polling).requestRefresh();

            tx.executeWithoutResult(transaction -> context.publishEvent(new ExecutionSettingsChangedEvent()));
            verify(polling, times(2)).requestRefresh();
            assertThat(committedPoll.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void splitWorkerAcknowledgesCommittedSettingsWhileItsTimersRetryTheSameRevision() throws Exception {
        var old = settings.getRuntimeSettings();
        var newCron = "0 33 4 * * *";
        int newIntervalSeconds = 30;
        var newInterval = Duration.ofSeconds(newIntervalSeconds);
        var writerToken = adminToken();
        var scheduler = mock(TaskScheduler.class);
        var originalCleanup = mock(ScheduledFuture.class);
        var originalSampling = mock(ScheduledFuture.class);
        var replacementCleanup = mock(ScheduledFuture.class);
        var replacementSampling = mock(ScheduledFuture.class);
        var failCronRead = new AtomicBoolean(true);
        var rejectSampling = new AtomicBoolean(true);
        var cronSettings = mock(WorkspaceRetentionSettings.class);
        when(cronSettings.getWorkspaceCleanupCron()).thenAnswer(call -> {
            var cron = systemSettings.getWorkspaceCleanupCron();
            if (newCron.equals(cron) && failCronRead.getAndSet(false)) {
                throw new IllegalStateException("workspace settings read unavailable");
            }
            return cron;
        });
        when(scheduler.schedule(any(Runnable.class), any(Trigger.class))).thenAnswer(call ->
                newCron.equals(call.getArgument(1, CronTrigger.class).getExpression()) ? replacementCleanup : originalCleanup);
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), any(Duration.class))).thenAnswer(call -> {
            if (!newInterval.equals(call.getArgument(1, Duration.class))) {
                return originalSampling;
            }
            if (rejectSampling.getAndSet(false)) {
                throw new RejectedExecutionException("metrics scheduler temporarily unavailable");
            }
            return replacementSampling;
        });
        var initialPoll = new CountDownLatch(1);
        var finishInitialPoll = new CountDownLatch(1);
        var rejectedPoll = new CountDownLatch(1);
        var allowRetry = new CountDownLatch(1);
        var pollCount = new AtomicInteger();
        var pollingStore = mock(SettingsRepository.class);
        when(pollingStore.findById(SystemJobs.WORKER_SETTINGS_INTERVAL_KEY)).thenAnswer(call -> {
            switch (pollCount.incrementAndGet()) {
                case 1 -> {
                    initialPoll.countDown();
                    assertThat(finishInitialPoll.await(10, TimeUnit.SECONDS)).isTrue();
                }
                case 2 -> {
                    rejectedPoll.countDown();
                    assertThat(allowRetry.await(10, TimeUnit.SECONDS)).isTrue();
                }
                default -> { }
            }
            return Optional.empty();
        });
        var session = registerWorker("retry-system-timers", "/retry-system-timers");
        try (var worker = new AnnotationConfigApplicationContext()) {
            var applier = new WorkerSettingsApplier(revisions, session, registry, worker);
            var lifecycle = mock(WorkerRuntimeLifecycle.class);
            doAnswer(call -> {
                applier.refresh();
                return null;
            }).when(lifecycle).refreshSettings();
            worker.registerBean(TransactionalEventListenerFactory.class);
            worker.registerBean(JobRegistry.class, () -> new JobRegistry(worker));
            worker.registerBean(RunWorkspaceCleanupJob.class, () -> new WorkerWorkspacePreparationConfiguration()
                    .ownedRunWorkspaceCleanupJob(mock(OwnedRunWorkspaceRetention.class), cronSettings, scheduler,
                            worker.getBeanProvider(WorkerSettingsPolling.class), worker.getBean(JobRegistry.class)));
            worker.registerBean(ServerMetricSamplerJob.class, () -> new WorkerMetricSamplingConfiguration()
                    .serverMetricSamplerJob(mock(ServerMetricSamplerService.class), systemSettings, scheduler,
                            worker.getBeanProvider(WorkerSettingsPolling.class), worker.getBean(JobRegistry.class)));
            worker.registerBean(WorkerSettingsPolling.class, () -> new WorkerSettingsConfiguration()
                    .workerSettingsPolling(lifecycle, pollingStore, "25ms", worker.getBean(JobRegistry.class),
                            worker.getBeanProvider(RunWorkspaceCleanupJob.class), worker.getBeanProvider(ServerMetricSamplerJob.class)));
            worker.refresh();

            var cleanup = worker.getBean(RunWorkspaceCleanupJob.class);
            var sampling = worker.getBean(ServerMetricSamplerJob.class);
            var oldInterval = Duration.ofSeconds(old.serverMetricIntervalSeconds()).toString();
            try {
                assertThat(initialPoll.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(session.publishReady(revision(), ignored -> true)).isTrue();
                assertThat(cleanup.effectiveSchedule()).isEqualTo(old.workspaceCleanupCron());
                assertThat(sampling.effectiveSchedule()).isEqualTo(oldInterval);

                writeTimerSettings(writerToken, newCron, newIntervalSeconds);
                long desired = revision();
                finishInitialPoll.countDown();
                assertThat(rejectedPoll.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(failCronRead).isFalse();
                assertThat(rejectSampling).isFalse();
                assertThat(cleanup.effectiveSchedule()).isEqualTo(old.workspaceCleanupCron());
                assertThat(sampling.effectiveSchedule()).isEqualTo(oldInterval);
                verify(originalCleanup, never()).cancel(false);
                verify(originalSampling, never()).cancel(false);
                assertThat(registry.findByWorkerId(session.identity().workerId()).orElseThrow().settingsAppliedRevision())
                        .isEqualTo(desired);
                new TransactionTemplate(transactions).executeWithoutResult(transaction ->
                        assertThat(registry.lockAssignableWorkers("settings-profile", desired, Duration.ofMinutes(2)))
                                .contains(session.identity()));

                allowRetry.countDown();
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                    assertThat(cleanup.effectiveSchedule()).isEqualTo(newCron);
                    assertThat(sampling.effectiveSchedule()).isEqualTo(newInterval.toString());
                    verify(originalCleanup).cancel(false);
                    verify(originalSampling).cancel(false);
                });
                assertThat(revision()).isEqualTo(desired);
            } finally {
                finishInitialPoll.countDown();
                allowRetry.countDown();
            }
        } finally {
            writeTimerSettings(writerToken, old.workspaceCleanupCron(), old.serverMetricIntervalSeconds());
        }
    }

    @Test
    void retiredModelManifestDoesNotBlockWorkerReadiness() {
        var session = registerWorker("bad-manifest", "/bad-manifest");
        long desired = revision();
        jdbc.update("""
                INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                VALUES ('_internal.execution_profiles', '{"schema_version":2}', CURRENT_TIMESTAMP, 'test')
                """);
        try {
            var applier = new WorkerSettingsApplier(revisions, session, registry, ignored -> {});
            applier.refresh();
            assertThat(session.publishReady(desired, ignored -> true)).isTrue();
            var current = registry.findByWorkerId(session.identity().workerId()).orElseThrow();
            assertThat(current.settingsAppliedRevision()).isEqualTo(desired);
        } finally {
            jdbc.update("DELETE FROM system_settings WHERE setting_key = '_internal.execution_profiles'");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"runtime.acp_max_live_processes", "runtime.prompt_language"})
    void snapshotReadFailureRecordsTheDesiredRevision(String key) throws Exception {
        var session = registerWorker("bad-values", "/bad-values");
        long desired = revision();
        var previous = jdbc.queryForList("SELECT setting_value FROM system_settings WHERE setting_key = ?",
                String.class, key);
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            jdbc.update("""
                    INSERT INTO system_settings (setting_key, setting_value, updated_at, updated_by)
                    VALUES (?, 'broken', CURRENT_TIMESTAMP, 'test')
                    ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value
                    """, key);
        });
        try {
            new WorkerSettingsApplier(revisions, session, registry, ignored -> {}).refresh();
            var current = registry.findByWorkerId(session.identity().workerId()).orElseThrow();
            assertThat(current.settingsAppliedRevision()).isEqualTo(-1);
            assertThat(current.settingsApplyJson()).contains("SETTINGS_APPLY_FAILED");
            assertThat(new ObjectMapper().readTree(current.settingsApplyJson()).path("revision").asLong(-1))
                    .isEqualTo(desired);
        } finally {
            if (previous.isEmpty()) {
                jdbc.update("DELETE FROM system_settings WHERE setting_key = ?", key);
            } else {
                jdbc.update("UPDATE system_settings SET setting_value = ? WHERE setting_key = ?", previous.getFirst(), key);
            }
        }
    }

    @Test
    void deletingTheSelectedCatalogProviderAdvancesTheRevision() {
        var provider = providers.create("Catalog settings test", "github", "https://api.github.com",
                "test", "provider-test-token");
        settings.updateCatalogSettings(new UpdateCatalogSettingsCommand(null, null, null, null, null,
                null, null, null, null, provider.id(), null, null, "test"));
        long before = revision();
        providers.delete(provider.id(), "test");
        assertThat(settings.getRuntimeSettings().catalogScmProviderId()).isNull();
        assertThat(revision()).isEqualTo(before + 1);
    }

    private WorkerRegistrationSession registerWorker(String id, String workspace) {
        var session = new WorkerRegistrationSession(id, URI.create("http://worker:8080"), workspace,
                "settings-profile", registry, () -> 0, () -> true, () -> true);
        session.registerStarting();
        return session;
    }

    private Void recordRevision(CountDownLatch start, ConcurrentLinkedQueue<Long> revisions, Runnable update)
            throws InterruptedException {
        start.await();
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            update.run();
            revisions.add(revision());
        });
        return null;
    }

    private void updateTimeout(int timeout) {
        settings.updateRuntimeSettings(null, null, null, timeout, null, null, null, null, null, "test");
    }

    private String adminToken() throws Exception {
        var response = http.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).path("data").path("token").asText();
    }

    private void writeTimerSettings(String token, String cron, int interval) throws Exception {
        http.perform(put("/api/settings/runtime").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspace_cleanup_cron", cron,
                                "server_metric_interval_seconds", interval))))
                .andExpect(status().isOk());
    }

    private long revision() {
        return jdbc.queryForObject("""
                SELECT CAST(setting_value AS BIGINT) FROM system_settings
                WHERE setting_key = '_internal.settings_revision'
                """, Long.class);
    }
}
