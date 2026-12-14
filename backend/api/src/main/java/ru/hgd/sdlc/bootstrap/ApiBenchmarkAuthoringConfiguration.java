package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkBasketController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkDefinitionController;
import ru.hgd.sdlc.adapters.rest.benchmark.BenchmarkRunDeletionController;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({BenchmarkAuthoringConfiguration.class, BenchmarkBasketController.class, BenchmarkDefinitionController.class,
        BenchmarkRunDeletionController.class})
public class ApiBenchmarkAuthoringConfiguration {
}
