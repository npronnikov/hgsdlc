package ru.hgd.sdlc.adapters.persistence.assistant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.assistant.model.AssistantContextTurn;
import ru.hgd.sdlc.application.assistant.model.AssistantTurnDetails;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** State transitions are short DB transactions. No lock is held while a provider is answering. */
@Transactional
public class JdbcAssistantAgentSessions implements AssistantAgentSessions {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final UserIdentityQueries users;
    private final AssistantStateCipher cipher;

    public JdbcAssistantAgentSessions(JdbcTemplate jdbc, UserIdentityQueries users,
            @Value("${runtime.external-gate.secret-store-encryption-key:}") String key) {
        this.jdbc = jdbc;
        this.users = users;
        this.cipher = new AssistantStateCipher(key);
    }

    @Override
    public Optional<State> find(UUID id) {
        String scope = lockConversation(id);
        return jdbc.query("""
                SELECT agent, session_id, state, model, revision, status, access_scope
                FROM assistant_agent_sessions WHERE conversation_id = ?
                """, (row, index) -> {
            checkScope(scope, row.getString("access_scope"));
            if (!"READY".equals(row.getString("status"))) {
                throw new AcpRuntimeException("ACP_ASSISTANT_CHECKPOINT_FAILED",
                        "The last assistant turn has no confirmed checkpoint");
            }
            long revision = row.getLong("revision");
            return new State(row.getString("agent"), row.getString("session_id"),
                    cipher.decrypt(id, revision, row.getString("state")), row.getString("model"), revision);
        }, id).stream().findFirst();
    }

    @Override
    public Optional<String> selectedModel(UUID id) {
        String scope = lockConversation(id);
        return jdbc.queryForList("""
                SELECT model FROM assistant_agent_sessions
                WHERE conversation_id = ? AND access_scope = ? AND model IS NOT NULL
                """, String.class, id, scope).stream().findFirst();
    }

    @Override
    public void start(UUID id, String agent, String sessionId) {
        String scope = lockConversation(id);
        if (!jdbc.queryForList("SELECT 1 FROM assistant_agent_sessions WHERE conversation_id = ?", id).isEmpty()) {
            throw conflict();
        }
        jdbc.update("""
                INSERT INTO assistant_agent_sessions
                    (conversation_id, agent, session_id, access_scope, status, updated_at)
                VALUES (?, ?, ?, ?, 'READY', CURRENT_TIMESTAMP)
                """, id, agent, sessionId, scope);
    }

    @Override
    public void beforePrompt(UUID id, String sessionId, String model, String prompt, long revision) {
        String scope = lockConversation(id);
        int updated = jdbc.update("""
                UPDATE assistant_agent_sessions SET model = COALESCE(?, model), status = 'SENDING',
                    sending_incarnation_id = (
                        SELECT w.incarnation_id FROM assistant_conversations c
                        JOIN run_workers w ON w.worker_id = c.worker_id WHERE c.id = ?
                    ), updated_at = CURRENT_TIMESTAMP
                WHERE conversation_id = ? AND session_id = ? AND revision = ?
                  AND access_scope = ? AND status = 'READY'
                """, model, id, id, sessionId, revision, scope);
        if (updated != 1) throw conflict();
        jdbc.update("""
                INSERT INTO assistant_context_turns (conversation_id, revision, model, prompt, status, created_at)
                VALUES (?, ?, ?, ?, 'SENDING', CURRENT_TIMESTAMP)
                """, id, revision + 1, model, SecretRedactor.redact(prompt));
    }

    @Override
    public void checkpoint(UUID id, String sessionId, byte[] state) {
        long revision = sendingRevision(id, sessionId);
        int updated = jdbc.update("""
                UPDATE assistant_agent_sessions SET state = ?, updated_at = CURRENT_TIMESTAMP
                WHERE conversation_id = ? AND session_id = ? AND status = 'SENDING'
                """, cipher.encrypt(id, revision + 1, state), id, sessionId);
        if (updated != 1) throw conflict();
    }

    @Override
    public void finishPrompt(UUID id, String sessionId, String answer, boolean success, AssistantTurnDetails details) {
        long revision = sendingRevision(id, sessionId) + 1;
        int updated = jdbc.update("""
                UPDATE assistant_context_turns SET answer = ?, details = ?, status = ?
                WHERE conversation_id = ? AND revision = ? AND status = 'SENDING'
                """, answer == null ? null : SecretRedactor.redact(answer), encode(details),
                success ? "DONE" : "FAILED", id, revision);
        if (updated != 1) throw conflict();
        jdbc.update("""
                UPDATE assistant_agent_sessions SET status = ?, revision = ?, updated_at = CURRENT_TIMESTAMP
                WHERE conversation_id = ?
                """, success ? "READY" : "FAILED", revision, id);
    }

    @Override
    public List<AssistantContextTurn> context(UUID id) {
        String scope = lockConversation(id);
        jdbc.queryForList("SELECT access_scope FROM assistant_agent_sessions WHERE conversation_id = ?",
                String.class, id).forEach(saved -> checkScope(scope, saved));
        return jdbc.query("""
                SELECT prompt, answer, status, created_at, model, details FROM assistant_context_turns
                WHERE conversation_id = ? ORDER BY revision
                """, (rs, i) -> new AssistantContextTurn(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getString(5), decode(rs.getString(6))), id);
    }

    private static String encode(AssistantTurnDetails details) {
        try {
            return details == null ? null : SecretRedactor.redactJson(JSON.writeValueAsString(details));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize assistant turn metadata", e);
        }
    }

    private static AssistantTurnDetails decode(String data) {
        try {
            return data == null ? null : JSON.readValue(data, AssistantTurnDetails.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read assistant turn metadata", e);
        }
    }

    private long sendingRevision(UUID id, String sessionId) {
        return jdbc.queryForList("""
                SELECT revision FROM assistant_agent_sessions
                WHERE conversation_id = ? AND session_id = ? AND status = 'SENDING' FOR UPDATE
                """, Long.class, id, sessionId).stream().findFirst().orElseThrow(JdbcAssistantAgentSessions::conflict);
    }

    private String lockConversation(UUID id) {
        var owner = jdbc.queryForList("""
                SELECT owner_user_id FROM assistant_conversations WHERE id = ? AND deleted_at IS NULL FOR UPDATE
                """, UUID.class, id).stream().findFirst().orElseThrow(() -> new NotFoundException("Conversation not found"));
        var user = users.findById(owner).filter(u -> u.isEnabled())
                .orElseThrow(() -> new NotFoundException("Conversation not found"));
        return owner + "/" + user.getTeamId() + "/" + user.getTeamRole() + "/" + user.getGlobalRole()
                + "/" + user.getEffectiveRoles().stream().sorted().toList();
    }

    private static void checkScope(String current, String saved) {
        if (!current.equals(saved)) {
            throw new AcpRuntimeException("ACP_ASSISTANT_SESSION_UNAVAILABLE", "Assistant permissions have changed");
        }
    }

    private static ConflictException conflict() {
        return new ConflictException("The assistant session has changed or another turn is in progress");
    }
}
