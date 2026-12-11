package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkJudgeLogController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerBenchmarkSourceController;
import ru.hgd.sdlc.application.benchmark.BenchmarkCaseOwnership;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogFiles;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceInspector;
import ru.hgd.sdlc.application.benchmark.BenchmarkSourceWorkspace;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerBenchmarkReadConfiguration.LocalReads.class)
@Import({WorkerBenchmarkSourceController.class, WorkerBenchmarkJudgeLogController.class})
public class WorkerBenchmarkReadConfiguration {
    @Bean
    BenchmarkJudgeLogFiles benchmarkJudgeLogFiles(BenchmarkJudgeLogLookup lookup,
            ObjectProvider<WorkerRegistrationSession> registration, WorkerRegistryRepository registry) {
        return new BenchmarkJudgeLogFiles(lookup, registration, registry);
    }

    @Bean
    BenchmarkSourceInspector benchmarkSourceInspector(ExecutionRunRepository runs, RunRepositoryRepository repositories,
            RunWorkspacePaths paths, BenchmarkSourceAccess access, ObjectProvider<BenchmarkSourceWorkspace> workspaces) {
        return new BenchmarkSourceInspector(runs, repositories, paths, access, workspaces.getIfAvailable());
    }

    @Bean
    @Conditional(WorkerExecutionMode.V2Schema.class)
    BenchmarkSourceWorkspace benchmarkSourceWorkspace(BenchmarkCaseOwnership ownership,
            ObjectProvider<WorkerRegistrationSession> registration, RunWorkspacePaths paths,
            ProcessExecutionPort processes) {
        return new BenchmarkSourceWorkspace(ownership, registration, paths, processes);
    }

    static class LocalReads implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return ApplicationRole.read(environment) != ApplicationRole.API
                    || !WorkerExecutionMode.from(environment).schemaV2();
        }
    }
}
