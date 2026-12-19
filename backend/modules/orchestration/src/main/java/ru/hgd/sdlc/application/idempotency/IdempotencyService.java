package ru.hgd.sdlc.application.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.Map;

public class IdempotencyService {
    private final ObjectMapper objectMapper;

    public IdempotencyService(ObjectMapper objectMapper) {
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

    static void validateInput(String idempotencyKey, String scope, String requestHash) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ValidationException("Idempotency-Key is required");
        }
        if (scope == null || scope.isBlank()) {
            throw new ValidationException("Idempotency scope is required");
        }
        if (requestHash == null || requestHash.isBlank()) {
            throw new ValidationException("Idempotency request hash is required");
        }
    }

}
