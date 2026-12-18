package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;

@Configuration(proxyBeanMethods = false)
@Import(BenchmarkSourceOwnerAccess.class)
public class BenchmarkSourceOwnerConfiguration {
}
