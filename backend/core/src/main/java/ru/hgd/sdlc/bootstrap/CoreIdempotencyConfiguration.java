package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;

@Configuration(proxyBeanMethods = false)
public class CoreIdempotencyConfiguration {
    @Bean
    IdempotencyService idempotencyService(IdempotencyRepository receipts, ObjectMapper mapper) {
        return new IdempotencyService(receipts, mapper);
    }

    @Bean
    OperationGateway operationGateway(IdempotencyRepository receipts, ObjectMapper mapper,
            RunWakeUseCase wakeup, PlatformTransactionManager transactions,
            ActivityRequestContextPort requestContext) {
        return new OperationGateway(receipts, mapper, wakeup, transactions, requestContext);
    }
}
