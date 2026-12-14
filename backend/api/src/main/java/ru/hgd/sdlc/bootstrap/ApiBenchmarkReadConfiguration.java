package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkJudgeLogController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogReader;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogService;
import ru.hgd.sdlc.application.benchmark.BenchmarkLocalJudgeLogReader;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import(BenchmarkJudgeLogController.class)
public class ApiBenchmarkReadConfiguration {
    @Bean
    @Primary
    BenchmarkJudgeLogService benchmarkJudgeLogService(BenchmarkJudgeLogLookup lookup,
            ObjectProvider<BenchmarkJudgeLogReader> remoteReaders, ObjectProvider<BenchmarkLocalJudgeLogReader> localReaders) {
        return new BenchmarkJudgeLogService(lookup, remoteReaders, localReaders);
    }
}
