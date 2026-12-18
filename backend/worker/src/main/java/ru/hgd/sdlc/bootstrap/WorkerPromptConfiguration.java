package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.ExecutionTraceBuilder;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.PromptLanguageSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Import({AgentPromptBuilder.class, ExecutionTraceBuilder.class, RunUserFileService.class})
public class WorkerPromptConfiguration {
    @Bean
    PromptLanguageSettings promptLanguageSettings(WorkerSettingQueries repository, SettingsNormalizer normalizer) {
        var settings = new WorkerExecutionSettings(repository::findById);
        return () -> settings.promptLanguage(normalizer);
    }
}
