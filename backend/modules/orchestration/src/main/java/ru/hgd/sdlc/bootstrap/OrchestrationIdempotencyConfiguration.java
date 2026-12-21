package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;

@Configuration(proxyBeanMethods = false)
public class OrchestrationIdempotencyConfiguration {
    @Bean
    IdempotencyService idempotencyService(ObjectMapper mapper) {
        return new IdempotencyService(mapper);
    }

    @Bean
    OperationGateway operationGateway(IdempotencyRepository receipts, ObjectMapper mapper,
            RunWakeUseCase wakeup, PlatformTransactionManager transactions,
            ObjectProvider<ActivityRequestContextPort> requestContext) {
        // журнал действий: ответ, взятый из сохранённого, не записывается как новое действие
        return new OperationGateway(receipts, mapper, wakeup, transactions, requestContext.getIfAvailable());
    }
}
