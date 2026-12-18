package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.mcp.McpSettingsResolver;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;

@Import({McpPersistenceConfiguration.class, McpSettingsResolver.class, ScmReadConfiguration.class,
        ScmGitAuthService.class})
public class IntegrationRunLaunchConfiguration {
}
