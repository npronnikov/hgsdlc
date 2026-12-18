package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryConfirmation;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblem;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class WorkerRecoveryJson {
    private static final JsonMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
    private static final TypeReference<LinkedHashMap<UUID, RecoveryConfirmation>> CONFIRMATIONS = new TypeReference<>() {};

    private WorkerRecoveryJson() {}

    static RecoveryProblem problem(String json) {
        if (json == null) {
            return null;
        }
        try {
            return JSON.readValue(json, RecoveryProblem.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid worker recovery problem", e);
        }
    }

    static Map<UUID, RecoveryConfirmation> confirmations(String json) {
        if (json == null) {
            return Map.of();
        }
        try {
            var stored = JSON.readValue(json, CONFIRMATIONS);
            if (stored == null || stored.entrySet().stream().anyMatch(entry -> entry.getValue() == null
                    || !entry.getKey().equals(entry.getValue().predecessorIncarnationId()))) {
                throw new IllegalStateException("Invalid worker recovery confirmation keys");
            }
            return stored;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid worker recovery confirmations", e);
        }
    }

    static String write(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write worker recovery metadata", e);
        }
    }
}
