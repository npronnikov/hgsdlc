package ru.hgd.sdlc.application.execution.port.out;

import java.util.List;
import java.util.UUID;

public interface OwnedGateInputRepository {
    boolean lockAttempt(UUID runId, UUID attemptId);

    boolean stage(UUID runId, UUID gateId, UUID commandId, List<AcceptedFile> files);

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
