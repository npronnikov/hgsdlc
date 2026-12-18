package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.RuntimeSettingsAssembler;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Configuration(proxyBeanMethods = false)
class ExecutionSettingsConfiguration {
    @Bean
    ExecutionSettingsRevisions executionSettingsRevisions(WorkerSettingQueries settings, RuntimeSettingsAssembler assembler) {
        return new ExecutionSettingsRevisions(settings, () -> {
            var values = assembler.getRuntimeSettings();
            return new AcpCapacityLimits(values.acpMaxLiveProcesses(), values.assistantMaxSessions(),
                    values.benchmarkMaxSessions());
        });
    }
}
