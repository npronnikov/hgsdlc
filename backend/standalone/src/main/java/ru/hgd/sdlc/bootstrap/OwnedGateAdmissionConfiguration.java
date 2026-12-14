package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, OwnedRunAdmissionConfiguration.AdmissionRole.class})
@Import(OwnedGateAdmission.class)
class OwnedGateAdmissionConfiguration {
}
