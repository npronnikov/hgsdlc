package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.scheduling.ScheduledJobHandler;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerJobResult;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;

import java.util.function.Function;

/**
 * Плановая задача журнала действий: очистка строк с истёкшим сроком хранения. Собственные условия
 * у конфигурации не дублируются — их даёт импортирующая сборка задач роли API: задача идёт через
 * планировщик, только там, где он включён. У worker этих bean-ов нет.
 */
@Configuration(proxyBeanMethods = false)
public class UserActivitySchedulerConfiguration {

    @Bean
    ScheduledJobHandler scheduledUserActivityCleanup(UserActivityCleanupJob cleanup) {
        return new Handler(SchedulerJobName.USER_ACTIVITY_CLEANUP, invocation -> {
            if (!invocation.ownsLease()) throw new SchedulerLeaseLostException();
            cleanup.cleanup();
            return SchedulerJobResult.succeeded(SchedulerJobResult.Summary.EMPTY);
        });
    }

    private record Handler(SchedulerJobName job,
                           Function<ScheduledJobHandler.Context, SchedulerJobResult> action) implements ScheduledJobHandler {
        @Override
        public SchedulerJobResult execute(Context context) {
            return action.apply(context);
        }
    }
}
