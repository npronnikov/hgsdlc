package ru.hgd.sdlc.application.execution.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OwnedGateInputRepository {
    boolean lockAttempt(UUID runId, UUID attemptId);

    boolean markPendingGate(UUID runId, UUID gateId);

    boolean stage(UUID runId, UUID gateId, UUID commandId, List<AcceptedFile> files);

    Optional<UUID> pendingGateId(UUID runId);

    List<AcceptedFile> findFiles(UUID runId, UUID gateId, UUID commandId);

    boolean clearPendingGate(UUID runId, UUID gateId);


    record AcceptedFile(int fileNo, String name, byte[] content) {
        public AcceptedFile {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
