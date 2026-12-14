package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class WorkerWorkspaceFilesystemConfiguration {
    @Bean
    WorkspacePort workspacePort() {
        return new DefaultWorkspaceAdapter();
    }
}
