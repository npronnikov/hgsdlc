package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkReportReadController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkRunReadController;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({BenchmarkRunReadController.class, BenchmarkReportReadController.class})
public class ApiBenchmarkReportReadConfiguration {
}
