package ru.hgd.sdlc.runtime;

import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationExecutor;
import ru.hgd.sdlc.application.scheduling.SchedulerInvocationJournal;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerTarget;
import ru.hgd.sdlc.application.scheduling.SchedulerTaskData;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Exercises the composed job against both databases in the migration fixture. */
final class SystemDataPrunePersistenceChecks {
    static void verify(ApplicationContext context, JdbcTemplate jdbc, UUID user) {
        var now = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", OffsetDateTime.class);
        var expiredSession = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO sessions(id,user_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)
                """, expiredSession, user, SessionTokenHasher.hash(UUID.randomUUID().toString()),
                now.minusDays(2), now.minusDays(1));

        var oldMetric = metric(jdbc, now.minusDays(40));
        var middleMetric = metric(jdbc, now.minusDays(10));
        var freshMetric = metric(jdbc, now.minusDays(2));
        var oldReceipt = receipt(jdbc, now.minusHours(25));
        var freshReceipt = receipt(jdbc, now.minusHours(23));
        var pendingReceipt = receipt(jdbc, null);

        var oldHistory = history(jdbc, now.minusDays(40), now.minusDays(40));
        var middleHistory = history(jdbc, now.minusDays(10), now.minusDays(10));
        var freshHistory = history(jdbc, now.minusDays(2), now.minusDays(2));
        var unadvancedHistory = history(jdbc, now.minusDays(40), null);
        var recentAdvancement = history(jdbc, now.minusDays(40), now.minusDays(2));

        var journal = context.getBean(SchedulerInvocationJournal.class);
        var settings = context.getBean(SystemSettingStore.class);
        settings.updateServerMetricRetentionDays(30, "test");
        settings.updateSchedulerHistoryRetentionDays(30, "test");
        // журнал действий: истечение сессии сначала записывает плановая проверка, и только тогда очистка удаляет строку
        assertThat(run(context, now)).isEqualTo(processed(3));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE id=?", Integer.class, expiredSession)).isEqualTo(1);
        assertThat(context.getBean(AuthService.class).reportExpiredSessions()).isGreaterThanOrEqualTo(1);
        assertThat(run(context, now)).isEqualTo(processed(1));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE id=?", Integer.class, expiredSession)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sessions WHERE user_id=?", Integer.class, user)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT id FROM worker_metric_samples", UUID.class))
                .contains(middleMetric, freshMetric).doesNotContain(oldMetric);
        assertThat(jdbc.queryForList("SELECT id FROM idempotency_keys", UUID.class))
                .contains(freshReceipt, pendingReceipt).doesNotContain(oldReceipt);
        assertThat(journal.find(oldHistory)).isEmpty();
        assertThat(journal.find(middleHistory)).isPresent();

        settings.updateServerMetricRetentionDays(7, "test");
        settings.updateSchedulerHistoryRetentionDays(7, "test");
        assertThat(run(context, now.plusSeconds(1))).isEqualTo(processed(2));
        assertThat(run(context, now.plusSeconds(2))).isEqualTo(processed(0));
        assertThat(jdbc.queryForList("SELECT id FROM worker_metric_samples", UUID.class))
                .contains(freshMetric).doesNotContain(middleMetric);
        assertThat(journal.find(middleHistory)).isEmpty();
        assertThat(journal.find(freshHistory)).isPresent();
        assertThat(journal.find(unadvancedHistory)).isPresent();
        assertThat(journal.find(recentAdvancement)).isPresent();
    }

    private static SchedulerJobResult run(ApplicationContext context, OffsetDateTime due) {
        var task = SchedulerTaskData.create(SchedulerJobName.SYSTEM_DATA_PRUNE, null, due.toInstant());
        context.getBean(SchedulerInvocationJournal.class).createOrRead(task);
        return context.getBean(SchedulerInvocationExecutor.class).execute(task.invocationId(), SchedulerTarget.global()).result();
    }

    private static UUID metric(JdbcTemplate jdbc, OffsetDateTime captured) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO worker_metric_samples(id,captured_at,mem_used_bytes,mem_total_bytes,worker_id,incarnation_id)
                VALUES (?,?,1,2,'prune-test-worker',?)
                """, id, captured, UUID.randomUUID());
        return id;
    }

    private static UUID receipt(JdbcTemplate jdbc, OffsetDateTime completed) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO idempotency_keys(id,idempotency_key,scope,request_hash,created_at,completed_at)
                VALUES (?,?,'retention-test','hash',?,?)
                """, id, id.toString(), completed == null ? OffsetDateTime.now().minusDays(3) : completed.minusDays(1), completed);
        return id;
    }

    private static UUID history(JdbcTemplate jdbc, OffsetDateTime finished, OffsetDateTime advanced) {
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO scheduler_job_executions(invocation_id, job_name, instance_id, scheduled_for,
                    target_kind, state, finished_at, result_code, result_summary, advanced_at)
                VALUES (?, 'scheduler-history-prune', 'global', ?, 'GLOBAL', 'SUCCEEDED',
                        ?, 'OK', '{"processed":2,"created":0,"skipped":0,"failed":0}', ?)
                """, id, finished, finished, advanced);
        return id;
    }

    private static SchedulerJobResult processed(long count) {
        return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(count, 0, 0, 0));
    }
}
