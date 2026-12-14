package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.analytics.AnalyticsController;
import ru.hgd.sdlc.adapters.rest.analytics.AnalyticsRestMapper;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewController;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewRestMapper;
import ru.hgd.sdlc.application.analytics.AnalyticsErrorProperties;
import ru.hgd.sdlc.application.analytics.TeamAnalyticsService;
import ru.hgd.sdlc.application.dashboard.OverviewService;
import ru.hgd.sdlc.application.project.ProjectAutonomyService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({OverviewController.class, OverviewRestMapper.class, OverviewService.class,
        AnalyticsController.class, AnalyticsRestMapper.class, AnalyticsErrorProperties.class,
        TeamAnalyticsService.class, ProjectAutonomyService.class})
public class ApiDashboardConfiguration {
}
