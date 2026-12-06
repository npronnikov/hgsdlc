package ru.hgd.sdlc.lab.runtime;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.RuntimeSettingsUpdatedEvent;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class ClusterSettingsService {
    private record Snapshot(long revision, Map<String, SystemSetting> values) {}

    private final JdbcTemplate db;
    private final WorkerRegistryService registry;
    private final ObjectProvider<SettingsService> settings;
    private final ApplicationEventPublisher events;
    private final WorkerTestControls controls;
    private final ThreadPoolTaskExecutor executor;
    private final TransactionTemplate snapshotRead;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(750)).build();
    private final ExecutorService notifications = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("settings-notify-", 0).factory());
    private final String secret;
    private volatile long appliedRevision = -1;
    private volatile long snapshotReads;
    private volatile String applyError;
    private volatile boolean applying;

    public ClusterSettingsService(JdbcTemplate db, WorkerRegistryService registry, ObjectProvider<SettingsService> settings,
                                  ApplicationEventPublisher events, WorkerTestControls controls,
                                  @Qualifier("applicationTaskExecutor") ThreadPoolTaskExecutor executor,
                                  PlatformTransactionManager manager, @Value("${lab.worker.secret}") String secret) {
        this.db = db;
        this.registry = registry;
        this.settings = settings;
        this.events = events;
        this.controls = controls;
        this.executor = executor;
        this.secret = secret;
        snapshotRead = new TransactionTemplate(manager);
        snapshotRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        snapshotRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshotRead.setReadOnly(true);
    }

    /** Serialize whole settings saves across JVMs before reading their starting values. */
    public void lockConfigurationWrite() {
        requireTransaction();
        db.queryForObject("SELECT revision FROM lab_settings_revision WHERE id=true FOR UPDATE", Long.class);
    }

    public long settingsSavedInTransaction() {
        requireTransaction();
        long revision = db.queryForObject("UPDATE lab_settings_revision SET revision=revision+1 WHERE id=true RETURNING revision", Long.class);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { notifications.submit(() -> notifyWorkers(revision)); }
        });
        return revision;
    }

    private void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Settings revision must share the settings transaction");
        }
    }

    private void notifyWorkers(long revision) {
        if (controls.disabled(WorkerTestControls.Point.SETTINGS_NOTIFY, registry.incarnation())) return;
        for (String endpoint : db.queryForList("SELECT endpoint FROM run_workers ORDER BY worker_id", String.class)) {
            var request = HttpRequest.newBuilder(URI.create(endpoint).resolve("/api/lab/internal/settings/apply"))
                    .timeout(Duration.ofSeconds(3)).header("X-Lab-Worker-Secret", secret)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"revision\":" + revision + "}")).build();
            // Delivery is a hint. The heartbeat repairs timeouts and missed recipients.
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).exceptionally(failure -> null);
        }
    }

    public synchronized void notified(long revision) {
        if (revision > appliedRevision) reconcile();
    }

    /** Heartbeat reads one number; full settings are loaded only when the applied version differs. */
    public synchronized void reconcile() {
        long wanted = db.queryForObject("SELECT revision FROM lab_settings_revision WHERE id=true", Long.class);
        if (wanted == appliedRevision) return;
        if (wanted < appliedRevision) throw new IllegalStateException("Settings revision moved backwards");
        Snapshot snapshot = snapshotRead.execute(tx -> {
            long revision = db.queryForObject("SELECT revision FROM lab_settings_revision WHERE id=true", Long.class);
            Map<String, SystemSetting> values = new LinkedHashMap<>();
            db.query("SELECT setting_key,setting_value,updated_at,updated_by FROM system_settings", row -> {
                var setting = new SystemSetting(row.getString(1), row.getString(2), row.getTimestamp(3).toInstant(), row.getString(4));
                values.put(setting.getSettingKey(), setting);
            });
            return new Snapshot(revision, values);
        });
        snapshotReads++;
        applying = true;
        try (var context = new ClusterSettingsSnapshotContext(snapshot.values())) {
            controls.hit(WorkerTestControls.Point.SETTINGS_APPLY, registry.incarnation());
            var runtime = settings.getObject().getRuntimeSettings();
            events.publishEvent(new RuntimeSettingsUpdatedEvent(true,
                    new AcpCapacityLimits(runtime.acpMaxLiveProcesses(), runtime.assistantMaxSessions(), runtime.benchmarkMaxSessions())));
            controls.hit(WorkerTestControls.Point.SETTINGS_APPLIED, registry.incarnation());
            int changed = db.update("""
                    UPDATE run_workers SET settings_applied_revision=?,settings_applied_at=clock_timestamp(),settings_apply_error=null
                    WHERE worker_id=? AND incarnation_id=?
                    """, snapshot.revision(), registry.workerId(), registry.incarnation());
            if (changed != 1) throw new IllegalStateException("Worker registration changed during settings application");
            appliedRevision = snapshot.revision();
            applyError = null;
        } catch (RuntimeException failure) {
            applyError = failure.getClass().getSimpleName();
            db.update("UPDATE run_workers SET settings_apply_error=? WHERE worker_id=? AND incarnation_id=?",
                    applyError, registry.workerId(), registry.incarnation());
            throw failure;
        } finally {
            applying = false;
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("worker_id", registry.workerId());
        result.put("settings_revision", db.queryForObject("SELECT revision FROM lab_settings_revision WHERE id=true", Long.class));
        result.put("applied_revision", appliedRevision);
        result.put("full_snapshot_reads", snapshotReads);
        result.put("executor_core", executor.getCorePoolSize());
        result.put("executor_max", executor.getMaxPoolSize());
        result.put("apply_error", applyError);
        result.put("applying", applying);
        return result;
    }

    @PreDestroy void close() { notifications.close(); }
}
