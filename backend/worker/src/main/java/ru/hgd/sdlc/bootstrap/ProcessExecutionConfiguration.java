package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

@Configuration(proxyBeanMethods = false)
public class ProcessExecutionConfiguration {
    @Bean
    public ProcessExecutionPort processExecutionPort(WorkerRunProcessState runState,
            ObjectProvider<WorkerRunProcesses> workerProcesses) {
        return new DefaultProcessExecutionAdapter(runState, workerProcesses.getIfAvailable());
    }
}
