package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.LongNode;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

record WorkerBenchmarkSourceRequest(@JsonProperty("worker_id") String workerId,
                                    @JsonProperty("incarnation_id") UUID incarnationId,
                                    @JsonProperty("source_version") JsonNode sourceVersion,
                                    List<String> aliases) {
    static final String OPERATION_PATH = "benchmark-source";
    static final String PATH = WorkerRunWorkspaceRequest.PATH + OPERATION_PATH;
    private static final Pattern ALIAS = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}");

    WorkerBenchmarkSourceRequest(Identity identity, long sourceVersion, List<String> aliases) {
        this(identity.workerId(), identity.incarnationId(), LongNode.valueOf(sourceVersion), aliases);
    }

    Identity requireIdentity() {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
            throw new ValidationException("A valid worker identity is required");
        }
        return new Identity(workerId, incarnationId);
    }

    long requireSourceVersion() {
        if (sourceVersion == null || !sourceVersion.isIntegralNumber() || !sourceVersion.canConvertToLong()
                || sourceVersion.longValue() < 0) {
            throw new ValidationException("source_version must be a nonnegative integer");
        }
        return sourceVersion.longValue();
    }

    List<String> requireAliases() {
        if (aliases == null || aliases.isEmpty()
                || aliases.stream().anyMatch(alias -> alias == null || !ALIAS.matcher(alias).matches())
                || Set.copyOf(aliases).size() != aliases.size()) {
            throw new ValidationException("aliases must contain distinct repository aliases");
        }
        return List.copyOf(aliases);
    }
}
