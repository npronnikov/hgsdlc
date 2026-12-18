package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.ReworkCheckpointReader;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerExecutionMode.V2Schema.class)
public class ApiReworkCheckpointConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
    @ConditionalOnMissingBean(ReworkCheckpointReader.class)
    ReworkCheckpointReader apiGateReworkCheckpointReader(CurrentRunLineService runLine, RunRepositoryRepository repositories,
            ExecutionAuditEventRepository audit, JsonPayloads json) {
        var workspace = new RunRepositoryWorkspaceService(repositories, () -> {
            throw new ConflictException("The Run has no recorded workspace");
        });
        return new ReworkCheckpointReader(runLine, workspace, audit, json);
    }
}
