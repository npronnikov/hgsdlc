package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.assistant.service.AdminPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.CatalogPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.DashboardPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.FlowDebugPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.ProjectPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.RunScopePageContextResolver;

@Import({AdminPageContextResolver.class, CatalogPageContextResolver.class, DashboardPageContextResolver.class,
        FlowDebugPageContextResolver.class, ProjectPageContextResolver.class, RunScopePageContextResolver.class})
public class WorkerAssistantPageContextConfiguration {
}
