package ru.hgd.sdlc.application.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class IdempotencyService {
    private final IdempotencyRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public String hashPayload(Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            return ChecksumUtil.sha256(json);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to serialize idempotency payload");
        }
    }

    public <T> T execute(
            String idempotencyKey,
            String scope,
            String requestHash,
            Class<T> responseType,
            Supplier<T> supplier
    ) {
        validateInput(idempotencyKey, scope, requestHash);

        IdempotencyRecord existing = repository.findByIdempotencyKeyAndScope(idempotencyKey, scope).orElse(null);
        if (existing != null) {
            return resolveExisting(existing, requestHash, responseType);
        }

        IdempotencyRecord record = IdempotencyRecord.builder()
                .id(UUID.randomUUID())
                .idempotencyKey(idempotencyKey)
                .scope(scope)
                .requestHash(requestHash)
                .createdAt(Instant.now())
                .build();

        // the in-progress marker must commit before the supplier runs: each repository call is its own
        // transaction, so a concurrent same-key request resolves to "in progress" instead of re-executing
        try {
            repository.saveAndFlush(record);
        } catch (DataIntegrityViolationException ex) {
            IdempotencyRecord concurrent = repository.findByIdempotencyKeyAndScope(idempotencyKey, scope)
                    .orElseThrow(() -> ex);
            return resolveExisting(concurrent, requestHash, responseType);
        }

        try {
            T response = supplier.get();
            record.setResponseJson(objectMapper.writeValueAsString(response));
            record.setCompletedAt(Instant.now());
            repository.save(record);
            return response;
        } catch (JsonProcessingException ex) {
            repository.delete(record);
            throw new ValidationException("Failed to serialize idempotent response");
        } catch (RuntimeException ex) {
            repository.delete(record);
            throw ex;
        }
    }

    private void validateInput(String idempotencyKey, String scope, String requestHash) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("Idempotency-Key is required");
        }
        // V11: колонка idempotency_key — VARCHAR(128); отказ до reservation, не 500 на вставке
        if (idempotencyKey.length() > 128) {
            throw ValidationException.ofViolations(List.of(new ru.hgd.sdlc.domain.shared.ValidationViolation(
                    ru.hgd.sdlc.domain.shared.ViolationCodes.MAX_LENGTH,
                    ru.hgd.sdlc.domain.shared.ValidationViolation.Location.HEADER, "/Idempotency-Key",
                    "Idempotency-Key must be at most 128 characters",
                    java.util.Map.of("max", 128, "unit", "characters"))), false);
        }
        if (scope == null || scope.isBlank()) {
            throw new ValidationException("Idempotency scope is required");
        }
        if (requestHash == null || requestHash.isBlank()) {
            throw new ValidationException("Idempotency request hash is required");
        }
    }

    private <T> T resolveExisting(IdempotencyRecord existing, String requestHash, Class<T> responseType) {
        if (!requestHash.equals(existing.getRequestHash())) {
            throw new ConflictException("Idempotency key reused with different request");
        }
        // completedAt, not responseJson: on some dialects a null JSON column reads back as the string "null"
        if (existing.getCompletedAt() == null) {
            throw new ConflictException("Idempotency key is already in progress");
        }
        return deserialize(existing.getResponseJson(), responseType);
    }

    private <T> T deserialize(String responseJson, Class<T> responseType) {
        try {
            return objectMapper.readValue(responseJson, responseType);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to deserialize idempotent response");
        }
    }
}
