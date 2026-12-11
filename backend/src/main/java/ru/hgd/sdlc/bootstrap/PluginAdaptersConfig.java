package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.executor.*;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

@Configuration
public class PluginAdaptersConfig {
    @Bean
    public WorkspacePort workspacePort() {
        return new DefaultWorkspaceAdapter();
    }

    @Bean
    public NodeExecutorPort aiNodeExecutor() {
        return new AiNodeExecutor();
    }

    @Bean
    public NodeExecutorPort commandNodeExecutor() {
        return new CommandNodeExecutor();
    }

    @Bean
    public NodeExecutorPort terminalNodeExecutor() {
        return new TerminalNodeExecutor();
    }

    @Bean
    public NodeExecutorPort humanInputNodeExecutor() {
        return new HumanInputNodeExecutor();
    }

    @Bean
    public NodeExecutorPort humanApprovalNodeExecutor() {
        return new HumanApprovalNodeExecutor();
    }
}
