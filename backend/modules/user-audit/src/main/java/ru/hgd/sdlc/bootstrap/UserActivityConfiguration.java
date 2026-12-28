package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.service.AuditDeliveryReporter;
import ru.hgd.sdlc.application.useractivity.service.AuditMetrics;
import ru.hgd.sdlc.application.useractivity.service.DefaultActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.service.DefaultUserActivityRecorder;
import ru.hgd.sdlc.application.useractivity.service.IdentityFactsListener;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityPolicyReporter;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsResolver;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;

/**
 * Журнал действий, сторона записи. Журнал пишется только из явных точек подключения контрольной
 * плоскости: HTTP-слой API (действия пользователей, аутентификация, отказы в доступе и отклонённые
 * запросы, настройки, адаптеры, учётные записи, вебхуки, ассистент) и службы вне запроса (запуски
 * по расписанию, очистка запусков, исходящие вызовы интеграций, доступность компонентов).
 * Системные события выполнения запуска остаются в аудите запуска: журнал их не читает и в домене
 * оркестрации для него точек захвата нет. Собирается сквозной сборкой
 * ({@code RuntimeCompositionConfiguration}) в каждой роли.
 */
@Configuration(proxyBeanMethods = false)
@Import({
        AuditUserActivityProperties.class,
        // без импорта метрики журнала — пустые операции: компонент никто не сканирует
        AuditMetrics.class,
        DefaultActivityDetailsSanitizer.class,
        UserActivitySettingsResolver.class,
        UserActivitySettingsCache.class,
        UserActivityWriter.class,
        DefaultUserActivityRecorder.class,
        AuditDeliveryReporter.class,
        UserActivityCleanupJob.class,
        UserActivityPolicyReporter.class,
        // подписчик единственного факта identity — отклонённого входа: служба входа журнал не знает
        IdentityFactsListener.class
})
public class UserActivityConfiguration {
}
