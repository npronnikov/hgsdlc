package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;
import ru.hgd.sdlc.application.settings.SettingsService;

final class AcpProcessManagerTestSupport {
    private AcpProcessManagerTestSupport() {}

    static AcpProcessManager create(SettingsService settings, RunWorkspacePaths paths,
            ExecutionRunRepository runs, ObjectMapper mapper) {
        return create(settings, paths, runs, mapper, event -> {});
    }

    static AcpProcessManager create(SettingsService settings, RunWorkspacePaths paths,
            ExecutionRunRepository runs, ObjectMapper mapper, ApplicationEventPublisher events) {
        return new AcpProcessManager(settings, paths, runs, mapper, events,
                new AcpProcessLauncher(settings, mapper, AgentTemplateLoaderTestSupport.fromApplicationConfig()));
    }
}
