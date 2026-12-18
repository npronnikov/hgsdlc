package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsRepositoryImpl;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;

@Configuration(proxyBeanMethods = false)
public class McpPersistenceConfiguration {
    @Bean
    McpServerSettingsRepository mcpServerSettingsRepository(McpServerSettingsJpaRepository repository) {
        return new McpServerSettingsRepositoryImpl(repository);
    }
}
