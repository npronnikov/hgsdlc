package ru.hgd.sdlc.bootstrap.api;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityEntityProjection;
import ru.hgd.sdlc.adapters.http.useractivity.RepositoryActivityEntityResolver;
import ru.hgd.sdlc.adapters.rest.auth.LoginFailureAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityDecisionBodyAdvice;
import ru.hgd.sdlc.adapters.rest.useractivity.ActivityEntityChanges;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityController;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityHttpInterceptor;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivityRestMapper;
import ru.hgd.sdlc.adapters.rest.useractivity.UserActivitySettingsController;
import ru.hgd.sdlc.application.useractivity.service.UserActivityQueryService;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityViewCoalescer;

/** Журнал действий в роли API: перехватчик и advice захвата запросов, чтение, сводка, выгрузка и настройки. */
@Import({UserActivityHttpInterceptor.class, ActivityDecisionBodyAdvice.class, LoginFailureAdvice.class,
        ActivityEntityChanges.class, ActivityEntityProjection.class, RepositoryActivityEntityResolver.class,
        UserActivityRestMapper.class, UserActivityController.class, UserActivitySettingsController.class,
        UserActivitySettingsService.class, UserActivityQueryService.class, UserActivityViewCoalescer.class})
class ApiUserActivityConfiguration {
}
