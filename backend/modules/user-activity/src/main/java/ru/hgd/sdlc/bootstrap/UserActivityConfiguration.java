package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.service.AuditDeliveryReporter;
import ru.hgd.sdlc.application.useractivity.service.DefaultComponentAvailabilityTracker;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultIntegrationCallRecorder;
import ru.hgd.sdlc.application.useractivity.service.DefaultUserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.RunAuditJournalBridge;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityIntegrityService;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsResolver;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;

/**
 * Журнал действий, сторона записи: нужна и API (захват запросов), и worker (мост аудита запусков).
 * Собирается сквозной сборкой ({@code RuntimeCompositionConfiguration}) в каждой роли.
 */
@Configuration(proxyBeanMethods = false)
@Import({
        AuditUserActivityProperties.class,
        DefaultActivityDetailsSanitizer.class,
        UserActivitySettingsResolver.class,
        UserActivitySettingsCache.class,
        UserActivityWriter.class,
        DefaultUserActivityRecorder.class,
        AuditDeliveryReporter.class,
        DefaultComponentAvailabilityTracker.class,
        RunAuditJournalBridge.class,
        DefaultIntegrationCallRecorder.class,
        UserActivityCleanupJob.class,
        UserActivityIntegrityService.class
})
public class UserActivityConfiguration {
}
