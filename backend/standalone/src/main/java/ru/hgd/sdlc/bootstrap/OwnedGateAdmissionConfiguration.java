package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;

@Configuration(proxyBeanMethods = false)
@Import(OwnedGateAdmission.class)
class OwnedGateAdmissionConfiguration {
}
