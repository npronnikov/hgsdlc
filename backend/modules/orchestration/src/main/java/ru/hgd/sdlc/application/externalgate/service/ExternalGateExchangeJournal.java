package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExchangeRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeDirection;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Serializes receipt and exchange journal writes for each External Gate execution. */
@Service
public class ExternalGateExchangeJournal {
    private final ExternalGateExecutionRepository executionRepository;
    private final ExternalGateExchangeRepository exchangeRepository;
    private final ObjectMapper objectMapper;
    private final ExternalGateProperties properties;

    public ExternalGateExchangeJournal(ExternalGateExecutionRepository executionRepository,
            ExternalGateExchangeRepository exchangeRepository, ObjectMapper objectMapper,
            ExternalGateProperties properties) {
        this.executionRepository = executionRepository;
        this.exchangeRepository = exchangeRepository;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    // Standalone writers start a short transaction; callback + exchange share their owning transaction.
    @Transactional
    public ExternalGateExchangeEntity appendExchange(AppendExchangeRequest request) {
        ExternalGateExecutionEntity execution = executionRepository.findByIdForUpdate(request.executionId())
                .orElseThrow(() -> new IllegalArgumentException("External gate not found: " + request.executionId()));
        // Дедупликация входящих событий по ключу
        if (request.dedupeKey() != null) {
            Optional<ExternalGateExchangeEntity> existing = exchangeRepository.findDuplicate(
                    request.executionId(), ExternalGateExchangeDirection.INBOUND, request.dedupeKey());
            if (request.direction() == ExternalGateExchangeDirection.INBOUND && existing.isPresent()) {
                ExternalGateExchangeEntity duplicate = existing.get();
                duplicate.setDuplicateCount(duplicate.getDuplicateCount() + 1);
                return exchangeRepository.save(duplicate);
            }
        }
        int sequenceNo = exchangeRepository.findMaxSequenceNo(request.executionId()) + 1;
        ExternalGateExchangeEntity exchange = exchangeRepository.save(ExternalGateExchangeEntity.builder()
                .id(UUID.randomUUID())
                .executionId(request.executionId())
                .sequenceNo(sequenceNo)
                .direction(request.direction())
                .exchangeType(request.exchangeType())
                .dedupeKey(request.dedupeKey())
                .requestMethod(request.requestMethod())
                .requestUrl(request.requestUrl())
                .requestHeadersJson(ExternalGateRedactor.cap(
                        toJson(ExternalGateRedactor.redactHeaders(request.requestHeaders())),
                        properties.getHeadersCapBytes()))
                .requestBody(ExternalGateRedactor.cap(
                        ExternalGateRedactor.redactBody(request.requestBody()), properties.getBodyCapBytes()))
                .responseCode(request.responseCode())
                .responseHeadersJson(ExternalGateRedactor.cap(
                        toJson(ExternalGateRedactor.redactHeaders(request.responseHeaders())),
                        properties.getHeadersCapBytes()))
                .responseBody(ExternalGateRedactor.cap(
                        ExternalGateRedactor.redactBody(request.responseBody()), properties.getBodyCapBytes()))
                .observation(request.observation())
                .errorCode(request.errorCode())
                .durationMs(request.durationMs())
                .createdAt(Instant.now())
                .build());
        pruneRetention(execution);
        return exchange;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAbandonedOwnedTrigger(UUID executionId, String reason) {
        exchangeRepository.findByExecutionIdOrderBySequenceNoDesc(executionId).stream()
                .filter(row -> "TRIGGER".equals(row.getExchangeType()))
                .findFirst()
                .filter(row -> "PENDING".equals(row.getObservation()))
                .ifPresent(row -> recordOwnedTriggerResponse(executionId, row.getId(), null,
                        "DELIVERY_UNKNOWN", "DELIVERY_UNKNOWN", reason, 0));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordOwnedTriggerResponse(UUID executionId, UUID exchangeId, ExternalGateHttpResponse response,
            String observation, String errorCode, String message, long durationMs) {
        var exchange = exchangeRepository.findById(exchangeId)
                .filter(row -> executionId.equals(row.getExecutionId()) && "TRIGGER".equals(row.getExchangeType())
                        && "PENDING".equals(row.getObservation()))
                .orElseThrow(() -> new IllegalStateException("The fenced trigger request exchange is missing"));
        if (response != null) {
            exchange.setResponseCode(response.statusCode());
            exchange.setResponseHeadersJson(ExternalGateRedactor.cap(toJson(ExternalGateRedactor.redactHeaders(
                    response.headers())), properties.getHeadersCapBytes()));
        }
        exchange.setResponseBody(ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(
                response == null ? message : response.body()), properties.getBodyCapBytes()));
        exchange.setObservation(observation);
        exchange.setErrorCode(errorCode);
        exchange.setDurationMs(durationMs);
        exchangeRepository.save(exchange);
    }

    /** Prunes the journal while the caller holds the execution lock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void pruneRetention(ExternalGateExecutionEntity execution) {
        UUID executionId = execution.getId();
        UUID firstId = exchangeRepository.findFirstByExecutionId(executionId)
                .map(ExternalGateExchangeEntity::getId).orElse(null);
        List<ExternalGateExchangeEntity> all = exchangeRepository.findByExecutionIdOrderBySequenceNoDesc(executionId);
        boolean unsettled = execution.getStatus() != ExternalGateExecutionStatus.RESOLVED
                && execution.getStatus() != ExternalGateExecutionStatus.TIMED_OUT
                && execution.getStatus() != ExternalGateExecutionStatus.FAILED
                && execution.getStatus() != ExternalGateExecutionStatus.CANCELLED;
        var protectedIds = new java.util.HashSet<UUID>();
        protectedIds.add(firstId);
        protectedIds.add(execution.getTerminalExchangeId());
        if (!all.isEmpty()) protectedIds.add(all.getFirst().getId()); // never reuse a sequence number
        for (var exchange : all) {
            // The commit-to-claim window and evidence I/O must not invalidate a resolver's reference.
            if (unsettled && ("TERMINAL".equals(exchange.getObservation())
                    || ("TRIGGER".equals(exchange.getExchangeType()) && "PENDING".equals(exchange.getObservation())))) {
                protectedIds.add(exchange.getId());
            }
        }
        protectedIds.remove(null);
        int remaining = Math.max(0, Math.max(2, properties.getMaxExchanges()) - protectedIds.size());
        for (var exchange : all) {
            if (protectedIds.contains(exchange.getId())) continue;
            if (remaining > 0) { remaining--; continue; }
            exchangeRepository.deleteById(exchange.getId());
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{}";
        }
    }

    public record AppendExchangeRequest(
            UUID executionId,
            ExternalGateExchangeDirection direction,
            String exchangeType,
            String dedupeKey,
            String requestMethod,
            String requestUrl,
            Map<String, String> requestHeaders,
            String requestBody,
            Integer responseCode,
            Map<String, String> responseHeaders,
            String responseBody,
            String observation,
            String errorCode,
            Long durationMs
    ) {
    }
}
