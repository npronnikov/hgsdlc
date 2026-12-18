package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;

@Import({RunCreationConfiguration.class, OrchestrationRunScheduleConfiguration.class})
public class RoleRunScheduleConfiguration {
}
