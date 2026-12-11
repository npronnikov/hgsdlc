package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDefinitionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkDeletionService;
import ru.hgd.sdlc.application.benchmark.BenchmarkRunService;

@Configuration(proxyBeanMethods = false)
@Import({BenchmarkBasketService.class, BenchmarkDefinitionService.class, BenchmarkDeletionService.class,
        BenchmarkRunService.class})
public class BenchmarkAuthoringConfiguration {
}
