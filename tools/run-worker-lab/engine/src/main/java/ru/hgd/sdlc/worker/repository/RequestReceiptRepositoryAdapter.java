package ru.hgd.sdlc.worker.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.application.port.out.RequestReceiptStorePort;
import ru.hgd.sdlc.worker.domain.GateSubmissionValidator;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.LabRunEntity.Flow;

@Repository
public class RequestReceiptRepositoryAdapter implements RequestReceiptStorePort {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public RequestReceiptRepositoryAdapter(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Runs inside the caller's transaction. A changed body with the same key throws LabException 409.
     * Action/serialization errors propagate and trigger rollback. If COMMIT succeeded but its reply was
     * lost, the next call with the same key returns the stored result without executing the action again.
     */
    @Override
    public <T> T once(String actor, UUID key, String scope, Object request, Class<T> type, Supplier<T> action) {
        String fingerprint = fingerprint(scope, request);
        int inserted = jdbc.update("""
                INSERT INTO lab_runtime.idempotency_keys(actor,request_key,fingerprint) VALUES (?,?,?)
                ON CONFLICT DO NOTHING
                """, actor, key, fingerprint);
        if (inserted == 0) {
            return jdbc.queryForObject("""
                    SELECT fingerprint,response FROM lab_runtime.idempotency_keys WHERE actor=? AND request_key=?
                    """, (rs, n) -> {
                        String saved = rs.getString(1);
                        if (!fingerprint.equals(saved) && !matchesPreviousCreateFingerprint(scope, request, saved)) {
                            throw LabException.conflict("Idempotency key reused with different input");
                        }
                        try {
                            return json.readValue(rs.getString(2), type);
                        } catch (JsonProcessingException failure) {
                            throw new IllegalStateException(failure);
                        }
                    }, actor, key);
        }
        T response = action.get();
        jdbc.update("UPDATE lab_runtime.idempotency_keys SET response=CAST(? AS jsonb) WHERE actor=? AND request_key=?",
                encode(response), actor, key);
        return response;
    }

    private boolean matchesPreviousCreateFingerprint(String scope, Object request, String saved) {
        if (!(request instanceof CreateRunCommand command)) return false;
        // Prior receipts hashed the fixture toggle instead of the selected Flow.
        var oldRequest = json.createObjectNode()
                .put("projectId", command.projectId().toString())
                .put("feature", command.feature())
                .put("sessionMode", command.sessionMode().name())
                .put("adjacentAi", command.flow() == Flow.FOLLOWUP);
        return fingerprint(scope, oldRequest).equals(saved);
    }

    private String fingerprint(String scope, Object request) {
        return GateSubmissionValidator.digest((scope + "\n" + encode(request)).getBytes(StandardCharsets.UTF_8));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
