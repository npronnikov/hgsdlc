package ru.hgd.sdlc.bootstrap;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.execution.GateReviewCommentEntity;
import ru.hgd.sdlc.domain.execution.GateReviewReplyEntity;

@Configuration(proxyBeanMethods = false)
public class OrchestrationIdempotencyConfiguration {
    /** Preserve previously serialized discussion fingerprints and immutable receipt JSON. */
    @Bean
    Jackson2ObjectMapperBuilderCustomizer gateReviewCommentJsonCompatibility() {
        return builder -> builder
                .mixIn(GateReviewCommentEntity.class, GateReviewCommentJson.class)
                .mixIn(GateReviewReplyEntity.class, GateReviewMessageJson.class);
    }

    public abstract static class GateReviewMessageJson {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public abstract Instant getDeletedAt();
    }

    public abstract static class GateReviewCommentJson extends GateReviewMessageJson {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        public abstract String getVisualContextJson();
    }

    @Bean
    IdempotencyService idempotencyService(ObjectMapper mapper) {
        return new IdempotencyService(mapper);
    }

    @Bean
    OperationGateway operationGateway(IdempotencyRepository receipts, ObjectMapper mapper,
            RunWakeUseCase wakeup, PlatformTransactionManager transactions) {
        return new OperationGateway(receipts, mapper, wakeup, transactions);
    }
}
