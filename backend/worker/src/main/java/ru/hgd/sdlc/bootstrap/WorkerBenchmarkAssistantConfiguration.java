package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.assistant.service.BenchPageContextResolver;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantArtifacts;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantLogs;
import ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantRunReader;

@Conditional(WorkerAssistantExecutionConfiguration.LocalExecution.class)
@Import({BenchPageContextResolver.class, BenchmarkAssistantArtifacts.class, BenchmarkAssistantLogs.class,
        BenchmarkAssistantRunReader.class})
public class WorkerBenchmarkAssistantConfiguration {
}
