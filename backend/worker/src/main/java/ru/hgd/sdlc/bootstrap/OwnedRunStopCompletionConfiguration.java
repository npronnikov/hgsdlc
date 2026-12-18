package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import(OwnedRunStopFinalizerConfiguration.class)
public class OwnedRunStopCompletionConfiguration {
}
