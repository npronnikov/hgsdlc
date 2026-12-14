package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.executor.*;
import ru.hgd.sdlc.application.execution.port.out.NodeExecutorPort;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Configuration
public class PluginAdaptersConfig {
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
