package ru.hgd.sdlc.lab.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ConversationOwnershipService {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final WorkerRegistryService registry;

    /** One authorized conversation row serializes all concurrent first live accesses. */
    public String owner(UUID conversation, UUID user, UUID requestedRun, String requestedWorker, boolean assign) {
        return transactions.execute(tx -> {
            var rows = db.queryForList("SELECT owner_user_id FROM assistant_conversations WHERE id=? AND deleted_at IS NULL FOR UPDATE", conversation);
            if (rows.isEmpty()) return null; // Preserve the native endpoint's missing/deleted-conversation behavior.
            if (!Objects.equals(user, rows.getFirst().get("owner_user_id"))) {
                throw new ForbiddenException("Conversation belongs to another user");
            }
            var assigned = db.queryForList("SELECT worker_id,bound_run_id FROM lab_assistant_assignment WHERE conversation_id=?", conversation);
            if (!assigned.isEmpty()) {
                var existing = assigned.getFirst();
                String worker = (String) existing.get("worker_id");
                UUID bound = (UUID) existing.get("bound_run_id");
                if ((requestedWorker != null && !requestedWorker.equals(worker))
                        || (bound != null && requestedRun != null && !bound.equals(requestedRun))) {
                    throw new ConflictException("Conversation owner or Run context differs; start a separate Run conversation");
                }
                return worker;
            }
            if (!assign) return requestedWorker;
            String worker;
            try { worker = requestedWorker == null ? registry.chooseAvailableWorkerId() : requestedWorker; }
            catch (ConflictException noCapacity) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No ready conversation worker"); }
            db.update("INSERT INTO lab_assistant_assignment(conversation_id,worker_id,bound_run_id) VALUES(?,?,?)",
                    conversation, worker, requestedRun);
            return worker;
        });
    }
}
