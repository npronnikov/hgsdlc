package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkReportReadController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkRunReadController;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeDefaults;
import ru.hgd.sdlc.application.benchmark.BenchmarkReportQueries;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({BenchmarkRunReadController.class, BenchmarkReportReadController.class, BenchmarkReportQueries.class,
        BenchmarkJudgeDefaults.class})
public class ApiBenchmarkReportReadConfiguration {
}
