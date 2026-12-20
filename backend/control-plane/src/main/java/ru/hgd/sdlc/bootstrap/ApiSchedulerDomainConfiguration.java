package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionException;
import ru.hgd.sdlc.application.assistant.port.in.AssistantChats;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportPublication;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunQueries;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.publication.PublicationPrPollService;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.RunRetentionCronPolicy;
import ru.hgd.sdlc.application.scheduling.ScheduledRunWake;
import ru.hgd.sdlc.application.scheduling.SchedulerExecutionState;
import ru.hgd.sdlc.application.scheduling.SchedulerHistoryRetentionPolicy;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSettings;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDeliveryUseCase;

import java.time.Duration;
import java.util.function.Function;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@ConditionalOnProperty(name = "hgsdlc.scheduler.enabled", havingValue = "true")
@Import({RoleRunScheduleConfiguration.class, RunScheduleDispatchJob.class})
public class ApiSchedulerDomainConfiguration {
    private static final int PRUNE_BATCH = 5000;
    private static final int IDEMPOTENCY_PRUNE_BATCH = 1000;

    @Bean
    ScheduledJobHandler scheduledRunDispatch(RunScheduleDispatchJob dispatch, ScheduledRunWake wake) {
        return new Handler(SchedulerJobName.RUN_SCHEDULE_DISPATCH, invocation -> dispatch.dispatchScheduled(invocation, wake));
    }

    @Bean
    ScheduledJobHandler scheduledCatalogPr(PublicationPrPollService publications) {
        return new Handler(SchedulerJobName.CATALOG_PR_QUEUE, invocation -> {
            // Catalog already holds its own cross-replica operation lease throughout the SCM call.
            if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
            return processed(publications.pollPrMergeStatus());
        });
    }

    @Bean
    SchedulerHistoryRetentionPolicy schedulerHistoryRetentionPolicy(SystemSettingStore settings) {
        return settings::getSchedulerHistoryRetentionDays;
    }

    @Bean
    RunRetentionCronPolicy runRetentionCronPolicy(SystemSettingStore settings) {
        return settings::getWorkspaceCleanupCron;
    }

    @Bean
    ScheduledJobHandler scheduledRunRetentionPurge(RunPurgeUseCase purge, SystemSettingStore settings,
            RunWorkspaceCleanupLogRepository historicalLogs, ClockPort clock) {
        return new Handler(SchedulerJobName.RUN_RETENTION_PURGE, invocation -> {
            int retention = settings.getWorkspaceRetentionDaysTerminal();
            var cutoff = invocation.task().scheduledFor().minus(Duration.ofDays(retention));
            var result = purge.purgeExpired(cutoff, invocation.task().invocationId(), invocation::transaction);
            var summary = new SchedulerJobResult.Summary(result.processed(), 0, result.skipped(), result.failed());
            try {
                invocation.transaction(() -> {
                    historicalLogs.deleteByCleanedAtBefore(clock.now().minus(Duration.ofDays(90)));
                    return null;
                });
            } catch (DataAccessException | TransactionException historyFailure) {
                // The durable count is already available even if pruning the historical file log fails.
                return new SchedulerJobResult(SchedulerExecutionState.FAILED, "PURGE_HISTORY_PRUNE_FAILED",
                        new SchedulerJobResult.Summary(result.processed(), 0, result.skipped(), result.failed() + 1));
            }
            return result.incomplete()
                    ? new SchedulerJobResult(SchedulerExecutionState.FAILED, "PURGE_INCOMPLETE", summary)
                    : SchedulerJobResult.succeeded(summary);
        });
    }

    @Bean
    ScheduledJobHandler scheduledChatExpiry(AssistantChats chats) {
        return new Handler(SchedulerJobName.ASSISTANT_CHAT_EXPIRY,
                invocation -> processed(invocation.transaction(chats::sweepExpiredConversations)));
    }

    @Bean
    ScheduledJobHandler scheduledMetricPrune(ServerMetricStore samples, ServerMetricSettings settings,
            ClockPort clock) {
        return new Handler(SchedulerJobName.WORKER_METRIC_PRUNE, invocation -> {
            int retention = settings.readSchedule().retentionDays();
            if (retention < 1) throw new IllegalArgumentException("Invalid metric retention");
            long deleted = 0;
            int count;
            do {
                count = invocation.transaction(() -> samples.deleteExpiredForScheduler(clock.now(), retention, PRUNE_BATCH));
                deleted += count;
            } while (count == PRUNE_BATCH);
            return processed(deleted);
        });
    }

    @Bean
    ScheduledJobHandler scheduledIdempotencyPrune(IdempotencyRepository receipts) {
        return new Handler(SchedulerJobName.IDEMPOTENCY_PRUNE, invocation -> {
            var cutoff = receipts.databaseNow().minus(Duration.ofHours(24));
            long deleted = 0;
            int count;
            do {
                count = invocation.transaction(() -> receipts.deleteCompletedBefore(cutoff, IDEMPOTENCY_PRUNE_BATCH));
                deleted += count;
            } while (count == IDEMPOTENCY_PRUNE_BATCH);
            return processed(deleted);
        });
    }

    @Bean
    ScheduledJobHandler scheduledBenchmarkReport(JdbcTemplate jdbc, ObjectMapper json, BenchmarkRunQueries runs,
            BenchmarkJudgeDefaults defaults) {
        var publication = new BenchmarkReportPublication(jdbc, json, runs, defaults);
        return new Handler(SchedulerJobName.BENCHMARK_REPORT, invocation -> {
            var summary = publication.publishFenced(operation -> invocation.transaction(operation::getAsBoolean));
            return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(summary.processed(), summary.created(),
                    summary.skipped(), summary.failed()));
        });
    }

    @Bean
    ScheduledJobHandler scheduledNotificationDelivery(NotificationDeliveryUseCase notifications) {
        return new Handler(SchedulerJobName.NOTIFICATION_DELIVERY, invocation -> {
            var result = notifications.deliverDue(10, () -> {
                if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
            });
            return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(
                    result.processed(), result.delivered(), result.deferred(), result.failed()));
        });
    }

    private static SchedulerJobResult processed(long count) {
        return SchedulerJobResult.succeeded(new SchedulerJobResult.Summary(count, 0, 0, 0));
    }

    private record Handler(SchedulerJobName job,
                           Function<ScheduledJobHandler.Context, SchedulerJobResult> action) implements ScheduledJobHandler {
        @Override
        public SchedulerJobResult execute(Context context) {
            return action.apply(context);
        }
    }
}
